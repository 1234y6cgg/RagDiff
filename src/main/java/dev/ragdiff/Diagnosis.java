package dev.ragdiff;

import java.util.*;

/** Observations are review hints. They never change the experiment or its gate. */
final class Diagnosis {
    enum Cause {
        SERVICE("接口异常","按 Trace ID 核查错误码和超时，修复后补跑失败请求。"),
        STAGE("链路阶段报错","检查报错阶段的服务日志与回退路径，验证回退结果是否可用。"),
        JUDGE("裁判异常","检查裁判响应格式、证据原文与服务配额，重新评审后再下结论。"),
        RETRIEVAL("粗召回缺失","核对文档是否已入库，再对比关键词与向量混合召回的候选覆盖率。"),
        RERANK("重排后丢失","回放重排前后的候选列表，比较不同重排模型和截断深度的 Recall@K。"),
        CONTEXT("上下文遗漏","检查去重、拼接与 Token 截断顺序，确认关键段落进入生成上下文。"),
        TOP_K("Top K 缺失 · 待定位","补充粗召回与重排文档列表，定位相关文档在哪一步丢失。"),
        REFUSAL("拒答策略","按可回答与应拒答两组校准置信度阈值，分别统计误拒与误答。"),
        GROUNDING("回答证据风险","复核裁判标出的冲突或无依据断言，要求关键事实附可定位的证据。"),
        RELEVANCE("回答偏题","对照用户意图与回答覆盖点，检查改写是否改变了问题含义。"),
        ANSWER("答案差异 · 待复核","逐项核对数字、条件和同义表达，补充可接受参考答案后重新计算 F1。"),
        CITATION("引用不匹配","检查生成引用是否指向实际检索文档，核对切块 ID 与标注的映射。"),
        LATENCY("响应超时限","对照慢请求的各阶段耗时和重试间隔，分别验证并发、缓存与超时配置。");

        final String title,action;
        Cause(String title,String action) { this.title=title; this.action=action; }
    }
    record Finding(Cause cause,String title,String evidence) {}
    record Review(String model,String status,String error,Pipeline.Review timing,Panel.Tokens tokens) {}
    record Side(String answer, List<String> retrieved, List<String> citations, Map<String,Double> scores,
                BatchRunner.Trace call, List<Review> reviews) {}
    record Item(String id,String question,String category,List<String> relevant,List<String> references,
                Side baseline,Side candidate,List<Finding> findings) {}
    record Cluster(String id,Cause cause,String title,List<String> members,List<String> keywords,String action) {}
    record Report(String id,String name,String mode,int total,int paired,int bad,int traced,
                  Map<String,Evaluator.Metric> metrics,List<Cluster> clusters,List<Item> items) {}
    private Diagnosis() {}

    static Report inspect(BatchRunner.Result result) {
        var samples=new LinkedHashMap<String,Experiment.Sample>();
        var report=result.report();
        var rows=new HashMap<String,Evaluator.Row>();
        var a=new HashMap<String,BatchRunner.Trace>();
        var b=new HashMap<String,BatchRunner.Trace>();
        var order=new LinkedHashSet<String>();
        for (var call:result.calls()) {
            order.add(call.id());
            (call.side().equals("candidate") ? b : a).put(call.id(),call);
            var q=call.unpairedQuestion();
            if (q!=null) samples.put(call.id(),q.pair(null,null));
        }
        if (report!=null) report.rows().forEach(row->rows.put(row.id(),row));
        if (result.experiment()!=null) for (var sample:result.experiment().cases()) {
            order.add(sample.id());
            samples.put(sample.id(),sample);
        }
        var items=new ArrayList<Item>();
        int traced=0,bad=0;
        for (String id:order) {
            var sample=samples.get(id);
            var row=rows.get(id);
            var baseline=side(a.get(id),sample==null ? null : sample.baseline(),report,row,false);
            var candidate=side(b.get(id),sample==null ? null : sample.candidate(),report,row,true);
            var spans=last(candidate.call);
            if (!spans.isEmpty()) traced++;
            var findings=new ArrayList<Finding>();
            failures(findings,baseline,"基线");
            failures(findings,candidate,"候选");
            if (row!=null && sample!=null) {
                var gate=result.experiment().gate();
                inspectPair(findings,sample,row,spans,report.k(),gate==null ? null : gate.maxP95Ms());
            }
            if (!findings.isEmpty()) bad++;
            items.add(new Item(id,sample==null ? "历史快照未保留失败题的题干" : sample.question(),
                    sample==null ? "" : sample.category(),sample==null ? List.of() : sample.relevant(),
                    sample==null ? List.of() : sample.references(),baseline,candidate,List.copyOf(findings)));
        }
        return new Report(result.id(),result.name(),result.mode(),result.total(),result.paired(),bad,traced,
                report==null ? Map.of() : report.metrics(),BadCases.cluster(items),items);
    }

    private static Side side(BatchRunner.Trace call,Experiment.Run run,Evaluator.Report report,
                             Evaluator.Row row,boolean candidate) {
        if (run==null && call!=null) run=call.unpairedRun();
        var reviews=new ArrayList<Review>();
        if (row!=null && row.judgment()!=null) {
            var r=candidate ? row.judgment().candidate() : row.judgment().baseline();
            var panel=report.judge().analysis();
            for (int i=0;i<(r.others()==null ? 1 : r.others().size()+1);i++) {
                var member=r.at(i);
                String model=panel==null ? report.judge().model() : panel.models().get(i).name();
                reviews.add(new Review(model,member.status(),member.error(),member.timing(),member.tokens()));
            }
        }
        return new Side(run==null ? null : run.answer(),run==null ? List.of() : run.retrieved(),
                run==null ? List.of() : run.citations(),row==null ? Map.of() : candidate ? row.candidate() : row.baseline(),
                call,reviews);
    }

    private static List<Pipeline.Span> last(BatchRunner.Trace call) {
        var capture=call==null ? null : call.capture();
        return capture==null || capture.last()==null ? List.of() : capture.last().spans();
    }

    private static void add(List<Finding> findings,Cause cause,String text) {
        findings.add(new Finding(cause,cause.title,text));
    }

    private static void failures(List<Finding> out,Side side,String label) {
        for (var span:last(side.call)) if (span.status()==Pipeline.Status.ERROR)
            add(out,Cause.STAGE,label+" · "+span.stage()+" 阶段返回 ERROR，耗时 "+span.durationMs()+" ms");
        if (side.call!=null && side.call.error()!=null)
            add(out,Cause.SERVICE,label+" · "+side.call.error()+"，尝试 "+side.call.attempts()+" 次，本题未进入配对评分");
        for (var review:side.reviews) if (review.error!=null)
            add(out,Cause.JUDGE,label+" · "+review.model+" · "+review.error);
    }

    private static void inspectPair(List<Finding> out,Experiment.Sample s,Evaluator.Row row,List<Pipeline.Span> spans,
                                    int k,Integer limit) {
        var run=s.candidate();
        var top=run.retrieved().stream().limit(k).toList();
        var flags=row.candidateSignals();
        var scores=row.candidate();
        // Only attribute a loss to a specific stage if ordered snapshots support it.
        var retrieval=unique(spans,Pipeline.Stage.RETRIEVE);
        var rank=unique(spans,Pipeline.Stage.RERANK);
        var context=unique(spans,Pipeline.Stage.CONTEXT);
        for (var doc:s.relevant()) {
            if (!top.contains(doc)) {
                if (retrieval!=null && !retrieval.documents().contains(doc) && !has(rank,doc) && !has(context,doc))
                    add(out,Cause.RETRIEVAL,doc+" 未出现在粗召回列表或最终 Top "+k);
                else if (has(retrieval,doc) && follows(rank,retrieval) && !rank.documents().stream().limit(k).toList().contains(doc)
                        && !has(context,doc))
                    add(out,Cause.RERANK,doc+" 在粗召回排第 "+(retrieval.documents().indexOf(doc)+1)+"，重排后未进入 Top "+k);
                else add(out,Cause.TOP_K,doc+" 不在最终 Top "+k+"，无法确定丢失阶段");
            } else if (context!=null && !has(context,doc) && (has(rank,doc) && follows(context,rank)
                    || rank==null && has(retrieval,doc) && follows(context,retrieval)))
                add(out,Cause.CONTEXT,doc+" 在最终检索结果中，但未进入生成上下文");
        }
        if (flags.contains("MISSING_ABSTENTION")) add(out,Cause.REFUSAL,"标注要求拒答，候选给出了回答");
        if (flags.contains("UNEXPECTED_ABSTENTION")) add(out,Cause.REFUSAL,"存在参考答案，候选选择了拒答");
        if (flags.contains("HALLUCINATION_RISK")) {
            var verdict=row.judgment().candidate().verdict();
            for (var claim:verdict.claims()) if (claim.label()!=Judge.Label.SUPPORTED)
                add(out,Cause.GROUNDING,(claim.label()==Judge.Label.CONTRADICTED ? "主裁判判定冲突" : "主裁判未找到依据")
                        +" · "+claim.text()+" · "+claim.reason());
        }
        if (flags.contains("LOW_RELEVANCE")) add(out,Cause.RELEVANCE,"主裁判相关性低于 0.5");
        if (s.answerable() && !run.abstained()) {
            double f1=scores.get("answerF1"),before=row.baseline().get("answerF1");
            if (f1<0.6 || before-f1>=0.15 || flags.contains("NUMBER_MISMATCH"))
                add(out,Cause.ANSWER,String.format(Locale.ROOT,"答案 F1 从 %.3f 到 %.3f%s，需核对语义",
                        before,f1,flags.contains("NUMBER_MISMATCH") ? "，数字与参考不一致" : ""));
        }
        if (flags.contains("NO_CITATION") || flags.contains("INVALID_CITATION"))
            add(out,Cause.CITATION,flags.contains("NO_CITATION") ? "未返回引用" : "存在未检索或未标为相关的引用");
        if (limit!=null && run.latencyMs()>limit)
            add(out,Cause.LATENCY,"单题耗时 "+run.latencyMs()+" ms 超过题集 P95 参考线 "+limit+" ms，需结合整批分位数判断");
    }

    private static boolean has(Pipeline.Span span,String doc) {
        return span!=null && span.documents().contains(doc);
    }
    private static boolean follows(Pipeline.Span later,Pipeline.Span earlier) {
        return later!=null && later.startMs()>=earlier.startMs()+earlier.durationMs();
    }
    private static Pipeline.Span unique(List<Pipeline.Span> spans,Pipeline.Stage stage) {
        var matches=spans.stream().filter(s->s.stage()==stage).toList();
        if (matches.size()!=1) return null;
        var s=matches.get(0);
        return s.status()==Pipeline.Status.OK && s.documents()!=null ? s : null;
    }
}
