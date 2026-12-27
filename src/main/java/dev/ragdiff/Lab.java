package dev.ragdiff;

import java.util.*;
import static dev.ragdiff.Dataset.require;

final class Lab {
    enum Split { FIXED, RECURSIVE, SEMANTIC }
    enum Search { BM25, TFIDF, HYBRID, DENSE, DENSE_HYBRID }
    enum Answer { EXTRACT, CHAT }
    record Strategy(Split split, int size, int overlap, Search search, boolean rerank, Answer answer) {
        boolean dense() { return search==Search.DENSE || search==Search.DENSE_HYBRID; }
        void validate(Models models) {
            require(split!=null && search!=null && answer!=null,"请选择切分、检索和回答方式");
            require(size>=48 && size<=1200 && overlap>=0 && overlap*2<size,"分块大小为 48 到 1200，重叠须小于一半");
            require(!(dense() || split==Split.SEMANTIC) || models.embed()!=null,"请先配置实验室向量模型");
            require(answer!=Answer.CHAT || models.chat()!=null,"请先配置实验室回答模型");
        }
    }

    record Models(ChatJudge embed, ChatJudge chat) {
        static Models load(Map<String,String> env) { return new Models(client(env,"EMBED"),client(env,"CHAT")); }
        private static ChatJudge client(Map<String,String> env,String type) {
            var values=new HashMap<String,String>();
            for(String key: List.of("URL","MODEL","API_KEY"))
                values.put("RAGDIFF_JUDGE_"+key,env.getOrDefault("RAGDIFF_LAB_"+type+"_"+key,""));
            try { return new ChatJudge(values); }
            catch (IllegalArgumentException e) { return null; }
        }
        static String name(ChatJudge client) { return client==null ? "" : client.info().model(); }
    }
    record Setup(Strategy strategy, int chunks, String embedding, String generator) {}
    record Coverage(int total, int baseline, int candidate) {}
    record Recipe(String datasetId, int version, int k, Setup baseline, Setup candidate, Coverage evidence) {}
    static Recipe recipe(Dataset dataset, LabIndex a, LabIndex b, int k, Experiment experiment) {
        var labels=new HashMap<String,Dataset.Annotation>();
        for(var row:dataset.approved()) labels.put(row.id(),row.label());
        int count=0, left=0, right=0;
        if(experiment!=null) for(var row:experiment.cases()) {
            if(!row.answerable()) continue;
            var label=labels.get(row.id());
            count++;
            if(row.baseline().contexts().getOrDefault(label.sourceId(),"").contains(label.quote())) left++;
            if(row.candidate().contexts().getOrDefault(label.sourceId(),"").contains(label.quote())) right++;
        }
        return new Recipe(dataset.id(),dataset.latest(),k,a.setup(),b.setup(),new Coverage(count,left,right));
    }

    // Stable source and question IDs let repeated demo runs share a history cohort.
    static Dataset demo() {
        var docs=List.of(
            new Dataset.Source("KB-01","备份与恢复","系统每天凌晨两点创建一次自动备份。备份期间可以正常读写，恢复操作需要管理员确认。切换套餐不改变已有快照的到期时间。专业版的自动备份保留 30 天。基础版的自动备份保留 7 天。手动快照需要手动删除。"),
            new Dataset.Source("KB-02","账号与权限","团队管理员可以邀请成员加入项目。邀请链接的有效期为 48 小时。成员离开团队后，已有备份仍由原团队管理。访客只能查看报告，不能创建备份。"),
            new Dataset.Source("KB-03","计费与退款","专业版按月计费。发票会在付款后 3 个工作日内开具。首次购买后 7 天内可以申请退款。退款原路退回，到账时间由银行决定。"),
            new Dataset.Source("KB-04","数据导出","访客不能导出项目数据。管理员可以导出 CSV 和 JSON 格式的报告。导出链接的有效期为 24 小时。导出记录保留 90 天。"),
            new Dataset.Source("KB-05","归档策略","归档项目将停止创建自动备份。归档后的项目可以在 60 天内恢复。恢复项目不会自动延长备份保留时间。"));
        var rows=new ArrayList<Dataset.Item>();
        add(rows,"KB-01","专业版的自动备份保留多久？","专业版的自动备份保留 30 天。");
        add(rows,"KB-02","邀请链接的有效期是多久？","邀请链接的有效期为 48 小时。");
        add(rows,"KB-03","首次购买后多久可以申请退款？","首次购买后 7 天内可以申请退款。");
        add(rows,"KB-04","导出链接的有效期是多久？","导出链接的有效期为 24 小时。");
        add(rows,"KB-05","归档后的项目多久可以恢复？","归档后的项目可以在 60 天内恢复。");
        add(rows,"KB-01","基础版的自动备份保留多久？","基础版的自动备份保留 7 天。");
        add(rows,"KB-03","支持哪些加密货币支付？","");
        return new Dataset("demo","星河云 · 产品手册",1,1,0,false,docs,rows);
    }
    private static void add(List<Dataset.Item> rows,String source,String question,String answer) {
        var label=new Dataset.Annotation(source,question,answer.isEmpty()?"拒答":"产品",
                answer.isEmpty()?List.of():List.of(answer),answer,Dataset.Difficulty.EASY,Dataset.State.APPROVED,"");
        rows.add(new Dataset.Item("LAB-"+(rows.size()+1),"MANUAL",label,0));
    }
}
