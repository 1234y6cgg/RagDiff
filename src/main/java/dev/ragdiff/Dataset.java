package dev.ragdiff;

import java.util.*;

/** A mutable draft is represented by successive immutable revisions. Published versions have their own sequence. */
public record Dataset(String id, String name, long revision, int latest, long updatedMs, boolean archived,
                      List<Source> sources, List<Item> items) {
    public enum Difficulty { EASY, MEDIUM, HARD }
    enum State { PENDING, APPROVED, REJECTED }
    record Source(String id, String name, String text) {}
    record Annotation(String sourceId, String question, String category, List<String> answers, String quote,
                      Difficulty difficulty, State state, String note) {}
    record Item(String id, String origin, Annotation label, long updatedMs) {
        BatchPlan.Question question() {
            var a=label;
            return new BatchPlan.Question(id,a.category,a.question,a.answers.isEmpty()?List.of():List.of(a.sourceId),
                    a.answers,a.difficulty);
        }
    }
    record Summary(String id, String name, long revision, int latest, long updatedMs, boolean archived,
                   int documents, int total, int approved) {}

    public Dataset {
        sources=List.copyOf(sources);
        items=List.copyOf(items);
    }

    static Dataset create(String name) {
        return new Dataset(UUID.randomUUID().toString(),text(name,80,"名称"),1,0,
                System.currentTimeMillis(),false,List.of(),List.of());
    }

    Summary summary() {
        return new Summary(id,name,revision,latest,updatedMs,archived,sources.size(),items.size(),approved().size());
    }

    Dataset settings(String title,boolean archive) {
        return new Dataset(id,text(title,80,"名称"),revision+1,latest,System.currentTimeMillis(),archive,sources,items);
    }

    private Dataset next(List<Source> documents,List<Item> rows,int version) {
        require(!archived,"请先恢复已归档的数据集");
        return new Dataset(id,name,revision+1,version,System.currentTimeMillis(),false,documents,rows);
    }

    Dataset add(Source source) {
        require(source!=null,"缺少文档");
        String code=text(source.id,100,"文档 ID");
        require(sources.size()<20 && sources.stream().noneMatch(s->s.id.equals(code)),"文档 ID 重复或超过 20 份");
        String content=text(source.text,60000,"文档正文");
        require(!content.contains("\0") && sources.stream().mapToInt(s->s.text.length()).sum()+content.length()<=200000,
                "文档包含空字符或数据集正文超过 20 万字符");
        var docs=new ArrayList<>(sources);
        docs.add(new Source(code,text(source.name,180,"文档标题"),content));
        return next(docs,items,latest);
    }

    Source source(String sourceId) {
        return sources.stream().filter(d->d.id.equals(sourceId)).findFirst()
                .orElseThrow(()->new IllegalArgumentException("请选择有效的来源文档"));
    }

    Dataset removeSource(String code) {
        var doc=source(code);
        require(items.stream().noneMatch(i->i.label.sourceId.equals(doc.id)),"请先移除引用该文档的题目");
        return next(sources.stream().filter(s->!s.id.equals(code)).toList(),items,latest);
    }

    Dataset remove(String itemId) {
        var rows=items.stream().filter(i->!i.id.equals(itemId)).toList();
        require(rows.size()!=items.size(),"未找到该题");
        return next(sources,rows,latest);
    }

    private Annotation validate(Annotation a) {
        require(a!=null && a.difficulty!=null && a.state!=null,"请指定难度和审核状态");
        var doc=source(a.sourceId);
        require(a.answers!=null && a.answers.size()<=5,"最多 5 个参考答案");
        var answers=a.answers.stream().map(x->text(x,1200,"参考答案")).toList();
        require(new HashSet<>(answers).size()==answers.size() &&
                answers.stream().allMatch(x->!Scoring.tokens(x).isEmpty()),"答案不能重复，且须含字母、文字或数字");
        String quote=Objects.toString(a.quote,"").strip();
        require(quote.length()<=2000 && doc.text.contains(quote) && (answers.isEmpty() || !quote.isBlank()),
                "可回答题需要填写来源文档中的连续原文，最多 2000 字符");
        String note=Objects.toString(a.note,"").strip();
        require(note.length()<=500,"审核备注最多 500 字符");
        return new Annotation(doc.id,text(a.question,2000,"问题"),text(a.category,60,"分类"),
                answers,quote,a.difficulty,a.state,note);
    }

    private static String key(String question) {
        return question.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Z}？?]+","");
    }

    private static Item item(String origin,Annotation a) {
        return new Item("Q-"+UUID.randomUUID().toString().replace("-","").substring(0,12),origin,a,System.currentTimeMillis());
    }

    Dataset edit(String itemId, Annotation input) {
        var a=validate(input);
        var rows=new ArrayList<Item>();
        boolean found=false;
        for (var i:items) {
            if (i.id.equals(itemId)) {
                found=true;
                rows.add(new Item(i.id,i.origin,a,System.currentTimeMillis()));
            } else {
                require(!key(i.label.question).equals(key(a.question)),"已有相同问题");
                rows.add(i);
            }
        }
        if (itemId==null) rows.add(item("MANUAL",a));
        else require(found,"未找到该题");
        require(rows.size()<=200,"每个草稿最多 200 题");
        return next(sources,rows,latest);
    }

    Dataset generated(String origin,List<Annotation> candidates,int count) {
        var rows=new ArrayList<>(items);
        var seen=new HashSet<String>();
        for (var i:items) seen.add(key(i.label.question));
        for (var input:candidates) {
            if (rows.size()>=200 || rows.size()-items.size()>=count) break;
            var a=validate(input);
            require(a.state==State.PENDING && !a.answers.isEmpty(),"生成结果须为可审核的问答");
            if (seen.add(key(a.question))) rows.add(item(origin,a));
        }
        require(items.size()!=rows.size(),"没有新的有效问答。可更换文档、选择其他难度或手动添加");
        return next(sources,rows,latest);
    }

    List<Item> approved() { return items.stream().filter(i->i.label.state==State.APPROVED).toList(); }

    Dataset publish() {
        require(!approved().isEmpty(),"至少需要一道已通过题目");
        return next(sources,items,latest+1);
    }

    Dataset snapshot() {
        return new Dataset(id,name,revision,latest,updatedMs,false,sources,approved());
    }

    Dataset restore(Dataset version) {
        require(id.equals(version.id),"版本所属数据集不符");
        return next(version.sources,version.items,latest);
    }

    BatchPlan plan(Difficulty level, String baseline, String candidate,int k) {
        var questions=approved().stream().filter(i->level==null || i.label.difficulty==level)
                .map(Item::question).toList();
        require(!questions.isEmpty(),"此难度下没有可评测题目");
        var plan=new BatchPlan(name+" · v"+latest+(level==null?"":" · "+level),baseline,candidate,k,null,4,
                30000,0,questions);
        plan.validate(false);
        try {
            require(Input.JSON.writeValueAsBytes(plan).length<=Input.LIMIT,"题集导出超过 5 MiB，请精简答案后再发布");
        } catch (java.io.IOException ex) { throw new IllegalArgumentException("题集无法导出"); }
        return plan;
    }

    static String text(String value,int max,String field) {
        require(value!=null && !value.isBlank() && value.strip().length()<=max,field+"不能为空且最多 "+max+" 字符");
        return value.strip();
    }
    static void require(boolean test,String message) { if (!test) throw new IllegalArgumentException(message); }
}
