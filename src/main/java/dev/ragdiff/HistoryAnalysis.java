package dev.ragdiff;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

final class HistoryAnalysis {
    record Score(double baseline, double candidate, int count, String cohort) {}
    record Change(String id, String question, double before, double after, double delta, String direction) {}
    record Difference(String metric, double before, double after, Double delta, String warning, String direction) {}
    record Comparison(String from, String to, List<Difference> metrics, List<Change> rows) {}

    private HistoryAnalysis() {}

    static String suite(BatchRunner.Result result, BatchPlan plan) throws IOException {
        var questions = new TreeMap<String, Object>();
        if (plan != null) {
            for (var q : plan.cases()) questions.put(q.id(), annotation(q.question(), q.relevant(), q.references()));
        } else {
            for (var s : result.experiment().cases()) {
                questions.put(s.id(), annotation(s.question(), s.relevant(), s.references()));
            }
        }
        if (result.lab()!=null) return hash(List.of(result.lab().datasetId(),result.lab().version(),questions));
        return hash(questions);
    }

    private static Object annotation(String text, List<String> docs, List<String> refs) {
        return List.of(text, new TreeSet<>(docs), new TreeSet<>(refs));
    }

    // Two runs can have the same number of usable answers yet cover different questions.
    static Map<String, Score> scores(BatchRunner.Result result, String suite) throws IOException {
        var scores = new TreeMap<String, Score>();
        var report = result.report();
        if (report == null) return scores;
        for (var entry : report.metrics().entrySet()) {
            var key = entry.getKey();
            var m = entry.getValue();
            var ids = report.rows().stream().filter(row -> row.candidate().containsKey(rowKey(key)))
                    .map(Evaluator.Row::id).sorted().toList();
            var judge = report.judge();
            Object rubric = judge != null && Set.of("faithfulness","relevance","hallucinationRate").contains(key)
                    ? List.of(judge.mode(), judge.model(), judge.rubric()) : "";
            String source = switch (result.mode()) {
                case "LAB", "DEMO", "EXAMPLE" -> result.mode();
                case "LIVE", "JUDGE" -> "HTTP";
                default -> "LOG";
            };
            var cohort = hash(List.of("v1", source, suite, report.k(), ids, rubric));
            scores.put(key, new Score(m.baseline(), m.candidate(), m.count(), cohort));
        }
        return scores;
    }

    static Comparison compare(HistoryStore.Entry a, HistoryStore.Entry b, String key,
                              BatchRunner.Result first, BatchRunner.Result second) {
        var metrics = new ArrayList<Difference>();
        var changes = new ArrayList<Change>();
        for (var item : a.scores().entrySet()) {
            String metric = item.getKey();
            Score left = item.getValue(), right = b.scores().get(metric);
            if (right == null) continue;
            String warning = null;
            if (!a.suite().equals(b.suite())) warning = "数据集版本、问题或参考标注不同";
            else if (a.k() != b.k()) warning = "Top K 不同";
            else if (a.code() >= 3 || b.code() >= 3) warning = "包含异常批次";
            else if (!left.cohort.equals(right.cohort)) warning = "来源、有效样本或裁判不同";
            Double delta = warning == null ? right.candidate - left.candidate : null;
            metrics.add(new Difference(metric, left.candidate, right.candidate, delta, warning,
                    delta == null ? "NA" : direction(metric, delta)));
            if (warning == null && metric.equals(key)) {
                var index = new HashMap<String, Evaluator.Row>();
                first.report().rows().forEach(row -> index.put(row.id(), row));
                var questions = new HashMap<String, String>();
                second.experiment().cases().forEach(s -> questions.put(s.id(), s.question()));
                for (var row : second.report().rows()) {
                    Double after = row.candidate().get(rowKey(key));
                    if (after == null) continue;
                    double before = index.get(row.id()).candidate().get(rowKey(key));
                    changes.add(new Change(row.id(), questions.get(row.id()), before, after,
                            after - before, direction(key, after - before)));
                }
                changes.sort(Comparator.comparingInt(c -> switch (c.direction) {
                    case "DOWN" -> 0; case "UP" -> 1; default -> 2;
                }));
            }
        }
        return new Comparison(a.id(), b.id(), metrics, changes);
    }

    static String direction(String key, double delta) {
        if (Math.abs(delta) < 1e-12) return "FLAT";
        boolean lower = key.equals("p95Ms") || key.equals("hallucinationRate");
        return (lower ? delta < 0 : delta > 0) ? "UP" : "DOWN";
    }

    private static String rowKey(String metric) { return metric.equals("p95Ms") ? "latencyMs" : metric; }

    private static String hash(Object data) throws IOException {
        try {
            byte[] bytes = Input.JSON.writeValueAsBytes(data);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
