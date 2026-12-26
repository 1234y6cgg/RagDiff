package dev.ragdiff;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;

public final class Evaluator {
    public record Row(String id, Map<String, Double> baseline, Map<String, Double> candidate,
                      List<String> baselineSignals, List<String> candidateSignals,
                      @JsonInclude(JsonInclude.Include.NON_NULL) Judge.Pair judgment) {}
    public record Metric(int count, double baseline, double candidate, double delta, Interval ci95) {}
    public record Interval(double low, double high) {}
    public record Check(String rule, double threshold, Double actual, boolean passed) {}
    public record Report(String name, String baseline, String candidate, int k, Map<String, Metric> metrics,
                         List<Row> rows, List<Check> checks, boolean passed,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Judge.Summary judge) {}

    public Report evaluate(Experiment experiment) {
        return evaluate(experiment, null);
    }

    public Report evaluate(Experiment experiment, Judge judge) {
        experiment.validate();
        if (judge != null) Judge.preflight(experiment);
        var pairs = judge == null ? null : experiment.cases().stream().map(judge::assess).toList();
        return aggregate(experiment, judge, pairs);
    }

    Report aggregate(Experiment experiment, Judge judge, List<Judge.Pair> pairs) {
        int k = experiment.k();
        var rows = java.util.stream.IntStream.range(0, experiment.cases().size())
                .mapToObj(i -> compare(experiment.cases().get(i), k, pairs == null ? null : pairs.get(i)))
                .toList();
        var metrics = new LinkedHashMap<String, Metric>();
        rows.stream().flatMap(row -> row.baseline.keySet().stream()).distinct()
                .forEach(key -> metrics.put(key.equals("latencyMs") ? "p95Ms" : key, summarize(key, rows)));
        var checks = check(experiment.gate(), metrics);
        var summary = judge == null ? null : judge.summarize(pairs);
        judgeChecks(checks, experiment.gate(), summary);
        return new Report(experiment.name(), experiment.baseline(), experiment.candidate(), k,
                metrics, rows, checks, checks.stream().allMatch(Check::passed), summary);
    }

    private Row compare(Experiment.Sample s, int k, Judge.Pair pair) {
        var base = Scoring.score(s, s.baseline(), k);
        var candidate = Scoring.score(s, s.candidate(), k);
        var baseSignals = Scoring.signals(s, s.baseline(), base);
        var candidateSignals = Scoring.signals(s, s.candidate(), candidate);
        if (pair != null) {
            baseSignals = pair.baseline().addSignals(baseSignals);
            candidateSignals = pair.candidate().addSignals(candidateSignals);
            // A missing or abstained side must not be silently scored as zero.
            if (pair.baseline().ok() && pair.candidate().ok()) {
                pair.baseline().addScores(base);
                pair.candidate().addScores(candidate);
            }
        }
        return new Row(s.id(), base, candidate, baseSignals, candidateSignals, pair);
    }

    private void judgeChecks(List<Check> checks, Experiment.Gate gate, Judge.Summary summary) {
        if (summary != null) {
            checks.add(new Check("judgeErrors", 0, (double) summary.errors(), summary.errors() == 0));
        }
        if (gate == null) return;
        var totals = summary == null ? null : summary.candidate();
        threshold(checks, "minFaithfulness", gate.minFaithfulness(), totals == null ? null : totals.faithfulness(), true);
        threshold(checks, "minRelevance", gate.minRelevance(), totals == null ? null : totals.relevance(), true);
        threshold(checks, "maxHallucinationRate", gate.maxHallucinationRate(),
                totals == null ? null : totals.hallucinationRate(), false);
    }

    private void threshold(List<Check> checks, String name, Double limit, Double value, boolean minimum) {
        if (limit == null) return;
        boolean passed = value != null && (minimum ? value + 1e-12 >= limit : value <= limit + 1e-12);
        checks.add(new Check(name, limit, value, passed));
    }

    private Metric summarize(String key, List<Row> rows) {
        var pairs = rows.stream().filter(r -> r.baseline.containsKey(key)).toList();
        int n = pairs.size();
        double[] a = new double[n], b = new double[n], changes = new double[n];
        for (int i = 0; i < n; i++) {
            a[i] = pairs.get(i).baseline.get(key);
            b[i] = pairs.get(i).candidate.get(key);
            changes[i] = b[i] - a[i];
        }
        if ("latencyMs".equals(key)) {
            Arrays.sort(a);
            Arrays.sort(b);
            int index = (int) Math.ceil(0.95 * n) - 1;
            return new Metric(n, a[index], b[index], b[index] - a[index], null);
        }
        double base = Arrays.stream(a).average().orElseThrow();
        double candidate = Arrays.stream(b).average().orElseThrow();
        return new Metric(n, base, candidate, candidate - base, bootstrap(changes));
    }

    // Resample paired differences so each question retains both of its observations.
    private Interval bootstrap(double[] changes) {
        if (changes.length < 2) return null;
        var random = new Random(42);
        double[] means = new double[2000];
        double[] sorted = changes.clone();
        Arrays.sort(sorted); // stable under input reordering
        for (int t = 0; t < means.length; t++) {
            double total = 0;
            for (int i = 0; i < sorted.length; i++) total += sorted[random.nextInt(sorted.length)];
            means[t] = total / sorted.length;
        }
        Arrays.sort(means);
        return new Interval(means[49], means[1949]);
    }

    private List<Check> check(Experiment.Gate gate, Map<String, Metric> metrics) {
        var checks = new ArrayList<Check>();
        if (gate == null) return checks;
        var recall = metrics.get("recall");
        var f1 = metrics.get("answerF1");
        threshold(checks, "minRecall", gate.minRecall(), recall == null ? null : recall.candidate, true);
        threshold(checks, "minAnswerF1", gate.minAnswerF1(), f1 == null ? null : f1.candidate, true);
        threshold(checks, "maxAnswerDrop", gate.maxAnswerDrop(), f1 == null ? null : Math.max(0, -f1.delta), false);
        if (gate.maxP95Ms() != null) {
            double value = metrics.get("p95Ms").candidate;
            checks.add(new Check("maxP95Ms", gate.maxP95Ms(), value, value <= gate.maxP95Ms()));
        }
        return checks;
    }
}
