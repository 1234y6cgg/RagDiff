package dev.ragdiff;

import java.io.IOException;
import java.util.*;

/** Only aggregate metrics and fixed taxonomy codes leave the server. */
final class QualityReport {
    record Action(String clusterId,String change,String validation) {}
    record Narrative(String summary,List<Action> actions) {}
    record Output(String model,long generatedMs,Panel.Tokens tokens,Narrative narrative) {}
    record Group(String id,Diagnosis.Cause cause,int count) {}
    record Evidence(int total,int paired,int bad,int traced,Map<String,Evaluator.Metric> metrics,List<Group> clusters) {}
    private static final String PROMPT="""
            你是 RAG 质量工程师。只根据提供的汇总统计，用中文撰写质量报告。total 是题数，paired 是配对题数，
            bad 是需复核题数，traced 是有上游阶段的候选题数。clusters 是最多 12 个主要问题簇，按题数排序。
            RERANK 指粗召回命中后重排丢失，TOP_K 表示缺少阶段证据，ANSWER 是词面差异，不能当作事实错误。
            指标 delta 为候选减基线，p95Ms 和 hallucinationRate 越低越好。不得臆造样本、根因或收益。
            输出严格 JSON {"summary":"现状和局限","actions":[{"clusterId":"C1","change":"具体优化实验","validation":"如何用指标验证"}]}。
            actions 选择最重要的 1 至 5 个不同簇，只能引用输入的 id，没有簇则返回空数组。summary 最多 1200 字，
            change 和 validation 各最多 500 字。不要 Markdown 或其他字段。
            """;
    private final Map<String,String> env;
    QualityReport(Map<String,String> env) { this.env=env; }

    private ChatJudge client() {
        return new ChatJudge(Map.of("RAGDIFF_JUDGE_URL",env.getOrDefault("RAGDIFF_ANALYST_URL",""),
                "RAGDIFF_JUDGE_MODEL",env.getOrDefault("RAGDIFF_ANALYST_MODEL",""),
                "RAGDIFF_JUDGE_API_KEY",env.getOrDefault("RAGDIFF_ANALYST_API_KEY","")));
    }
    String model() {
        try { return client().info().model(); }
        catch (IllegalArgumentException ignored) { return ""; }
    }
    Output generate(Diagnosis.Report report) {
        if (model().isEmpty()) throw new IllegalArgumentException("请配置 RAGDIFF_ANALYST_URL 和 RAGDIFF_ANALYST_MODEL");
        var groups=report.clusters().stream().limit(12).map(c->new Group(c.id(),c.cause(),c.members().size())).toList();
        var evidence=new Evidence(report.total(),report.paired(),report.bad(),report.traced(),report.metrics(),groups);
        try {
            var meter=new Judge.Meter();
            var response=client().complete(PROMPT,evidence,meter,Narrative.class);
            var allowed=new HashSet<String>();
            groups.forEach(g->allowed.add(g.id));
            if (response==null || invalid(response.summary,1200) || response.actions==null ||
                    response.actions.size()>5 || response.actions.isEmpty()!=groups.isEmpty())
                throw new IllegalArgumentException();
            for (var action:response.actions) {
                if (action==null || !allowed.remove(action.clusterId) || invalid(action.change,500) || invalid(action.validation,500))
                    throw new IllegalArgumentException();
            }
            return new Output(model(),System.currentTimeMillis(),meter.tokens,response);
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalArgumentException("分析模型调用失败、输出无效或引用了未知问题簇。已保留本地诊断。");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("报告生成已中断");
        }
    }

    private static boolean invalid(String value,int max) { return value==null || value.isBlank() || value.length()>max; }
}
