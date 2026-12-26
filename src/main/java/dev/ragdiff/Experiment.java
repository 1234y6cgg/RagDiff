package dev.ragdiff;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

public record Experiment(String name, String baseline, String candidate, int k, Gate gate, List<Sample> cases) {
    public record Sample(String id, String category, String question, List<String> relevant,
                         List<String> references, Run baseline, Run candidate,
                         @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                         Dataset.Difficulty difficulty) {
        public Sample(String id,String category,String question,List<String> relevant,List<String> references,
                      Run baseline,Run candidate) {
            this(id,category,question,relevant,references,baseline,candidate,null);
        }
        boolean answerable() {
            return !references.isEmpty();
        }
    }

    public record Run(List<String> retrieved, String answer, boolean abstained,
                      List<String> citations, int latencyMs, Map<String, String> contexts) {
        public Run(List<String> retrieved, String answer, boolean abstained,
                   List<String> citations, int latencyMs) {
            this(retrieved, answer, abstained, citations, latencyMs, null);
        }
    }

    public record Gate(Double minRecall, Double minAnswerF1, Double maxAnswerDrop, Integer maxP95Ms,
                       Double minFaithfulness, Double minRelevance, Double maxHallucinationRate) {
        public Gate(Double minRecall, Double minAnswerF1, Double maxAnswerDrop, Integer maxP95Ms) {
            this(minRecall, minAnswerF1, maxAnswerDrop, maxP95Ms, null, null, null);
        }
    }

    public void validate() {
        validate(true);
    }

    void validate(boolean withRuns) {
        text(name, "name", 120);
        text(baseline, "baseline", 60);
        text(candidate, "candidate", 60);
        require(!baseline.equals(candidate), "两个版本名需要不同");
        require(k >= 1 && k <= 100, "k 范围为 1 到 100");
        require(cases != null && !cases.isEmpty() && cases.size() <= 2000, "cases 需要 1 到 2000 个样本");
        if (gate != null) {
            fraction(gate.minRecall, "minRecall");
            fraction(gate.minAnswerF1, "minAnswerF1");
            fraction(gate.maxAnswerDrop, "maxAnswerDrop");
            fraction(gate.minFaithfulness, "minFaithfulness");
            fraction(gate.minRelevance, "minRelevance");
            fraction(gate.maxHallucinationRate, "maxHallucinationRate");
            require(gate.maxP95Ms == null || gate.maxP95Ms >= 0, "maxP95Ms 不能为负");
        }
        var ids = new HashSet<String>();
        boolean hasAnswer = false;
        for (int i = 0; i < cases.size(); i++) {
            Sample s = cases.get(i);
            String path = "cases[" + i + "].";
            require(s != null, path + "样本不能为空");
            text(s.id, path + "id", 80);
            require(ids.add(s.id), path + "id 重复");
            text(s.category, path + "category", 60);
            text(s.question, path + "question", 2000);
            strings(s.relevant, path + "relevant", 100, 200);
            strings(s.references, path + "references", 10, 4000);
            require(s.answerable() == !s.relevant.isEmpty(), path + "references 和 relevant 必须同时为空或同时非空");
            for (String ref : s.references) {
                require(!Scoring.tokens(ref).isEmpty(), path + "参考答案需要包含文字或数字");
            }
            hasAnswer |= s.answerable();
            if (withRuns) {
                run(s.baseline, path + "baseline.");
                run(s.candidate, path + "candidate.");
            }
        }
        if (!hasAnswer && gate != null) {
            require(gate.minRecall == null && gate.minAnswerF1 == null && gate.maxAnswerDrop == null,
                    "仅含无答案样本，不能设置 Recall 或 F1 门槛");
        }
    }

    static void run(Run run, String path) {
        require(run != null, path + "缺少运行结果");
        strings(run.retrieved, path + "retrieved", 100, 200);
        strings(run.citations, path + "citations", 100, 200);
        if (run.contexts != null) {
            int length = 0;
            for (var entry : run.contexts.entrySet()) {
                require(run.retrieved.contains(entry.getKey()), path + "contexts 中有未检索到的文档");
                String content = entry.getValue();
                require(content != null && !content.isBlank(), path + "证据原文不能为空");
                length += content.length();
            }
            require(length <= 24000, path + "证据原文总长超过 24000 字符");
        }
        require(run.latencyMs >= 0, path + "latencyMs 不能为负");
        require(run.answer != null && run.answer.length() <= 8000, path + "answer 缺失或超过 8000 字符");
        require(run.abstained || !run.answer.isBlank(), path + "回答为空时必须标记 abstained");
    }

    private static void strings(List<String> values, String path, int count, int length) {
        require(values != null && values.size() <= count, path + " 缺失或超过 " + count + " 项");
        var seen = new HashSet<String>();
        for (String value : values) {
            text(value, path, length);
            require(seen.add(value), path + " 有重复项");
        }
    }

    private static void text(String value, String path, int max) {
        require(value != null && !value.isBlank() && value.equals(value.strip()) && value.length() <= max,
                path + " 不能为空，首尾不能有空格，长度上限 " + max);
    }

    private static void fraction(Double value, String key) {
        require(value == null || (value >= 0 && value <= 1), key + " 范围为 0 到 1");
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
