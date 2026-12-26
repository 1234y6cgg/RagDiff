package dev.ragdiff;

import java.util.List;

public record BatchPlan(String name, String baseline, String candidate, int k, Experiment.Gate gate,
                        Integer concurrency, Integer timeoutMs, Integer retries, List<Question> cases) {
    public record Question(String id, String category, String question, List<String> relevant,
                           List<String> references,
                           @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                           Dataset.Difficulty difficulty) {
        public Question(String id, String category, String question, List<String> relevant,List<String> references) {
            this(id,category,question,relevant,references,null);
        }
        Experiment.Sample pair(Experiment.Run a, Experiment.Run b) {
            return new Experiment.Sample(id, category, question, relevant, references, a, b, difficulty);
        }
    }

    public BatchPlan {
        if (concurrency == null) concurrency = 4;
        if (timeoutMs == null) timeoutMs = 30000;
        if (retries == null) retries = 0;
    }

    void validate(boolean judge) {
        int limit = judge ? Judge.MAX_CASES : 200;
        if (cases == null || cases.isEmpty() || cases.size() > limit || cases.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException("题集需要 1 到 " + limit + " 条非空问题");
        }
        if (concurrency < 1 || concurrency > 16) throw new IllegalArgumentException("concurrency 范围为 1 到 16");
        if (timeoutMs < 100 || timeoutMs > 120000) throw new IllegalArgumentException("timeoutMs 范围为 100 到 120000");
        if (retries < 0 || retries > 2) throw new IllegalArgumentException("retries 范围为 0 到 2");
        var questions = cases.stream().map(q -> q.pair(null, null)).toList();
        new Experiment(name, baseline, candidate, k, gate, questions).validate(false);
    }
}
