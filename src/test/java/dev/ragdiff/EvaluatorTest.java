package dev.ragdiff;

import dev.ragdiff.Experiment.Gate;
import dev.ragdiff.Experiment.Run;
import dev.ragdiff.Experiment.Sample;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class EvaluatorTest {
    private final Evaluator evaluator = new Evaluator();
    private final Run good = new Run(List.of("A", "B"), "100 GB", false, List.of("A", "B"), 65);
    private final Run bad = new Run(List.of("X", "B", "A"), "10 GB", false, List.of("B", "Z"), 120);
    private final Run abstain = new Run(List.of(), "", true, List.of(), 35);

    private Sample question(Run a, Run b) {
        return new Sample("q", "plan", "How much storage?", List.of("A", "B"), List.of("100 GB"), a, b);
    }

    private Experiment experiment(Sample... cases) {
        return new Experiment("demo", "base", "new", 2, null, List.of(cases));
    }

    @Test void rankDiscountAndCutoffAreAppliedPerDocument() {
        var report = evaluator.evaluate(experiment(question(good, bad)));
        var m = report.metrics();
        assertEquals(1, m.get("ndcg").baseline(), 1e-12);
        assertEquals(0.5, m.get("recall").candidate());
        assertEquals(0.5, m.get("precision").candidate());
        assertEquals(0.5, m.get("mrr").candidate());
        double second = Math.log(2) / Math.log(3);
        assertEquals(second / (1 + second), m.get("ndcg").candidate(), 1e-12);
        assertNull(m.get("recall").ci95());
    }

    @Test void citationMustBeBothRetrievedAndRelevant() {
        Run run = new Run(List.of("A", "X"), "100 GB", false, List.of("A", "B", "X"), 1);
        var scores = Scoring.score(question(run, good), run, 1);
        assertEquals(1.0 / 3, scores.get("citationPrecision"));
        assertEquals(0.5, scores.get("citationRecall"));
        assertEquals(1.0, Scoring.score(question(good, good), good, 1).get("citationRecall"));
    }

    @Test void shortListDoesNotInflatePrecisionAndEmptyContextHasNoHits() {
        var scores = Scoring.score(question(good, abstain), good, 4);
        assertEquals(0.5, scores.get("precision"));
        var empty = Scoring.score(question(good, abstain), abstain, 4);
        empty.forEach((key,value) -> { if (!key.equals("latencyMs")) assertEquals(0, value); });
    }

    @Test void aliasesUnicodeAndDuplicateTokenCounts() {
        assertEquals(List.of("重","重","a","42"), Scoring.tokens("重重，Ａ ４２!"));
        assertEquals(2.0 / 3, Scoring.f1(Scoring.tokens("甲甲"), Scoring.tokens("甲")));
        Sample alias = new Sample("a", "b", "c", List.of("A"), List.of("一百", "１００  gb"), good, good);
        var m = evaluator.evaluate(experiment(alias)).metrics();
        assertEquals(1, m.get("exactMatch").candidate());
        assertEquals(1, m.get("answerF1").candidate());
    }

    @Test void incorrectNumbersGetFlaggedEvenWithTokenOverlap() {
        var row = evaluator.evaluate(experiment(question(good, bad))).rows().get(0);
        assertEquals(0.5, row.candidate().get("answerF1"));
        assertTrue(row.baselineSignals().isEmpty());
        assertEquals(List.of("PARTIAL_HIT_AT_K", "INVALID_CITATION", "NUMBER_MISMATCH"), row.candidateSignals());
    }

    @Test void abstentionHasItsOwnDenominator() {
        var unknown = new Sample("u", "plan", "Future price?", List.of(), List.of(), bad, abstain);
        var report = evaluator.evaluate(experiment(question(abstain, good), unknown));
        assertEquals(1, report.metrics().get("recall").count());
        assertEquals(1, report.metrics().get("abstention").count());
        assertEquals(1, report.metrics().get("abstention").delta());
        assertEquals(2, report.metrics().get("p95Ms").count());
        assertTrue(report.rows().get(1).baselineSignals().contains("MISSING_ABSTENTION"));
        assertTrue(report.rows().get(0).baselineSignals().contains("UNEXPECTED_ABSTENTION"));
        var only = evaluator.evaluate(experiment(unknown));
        assertFalse(only.metrics().containsKey("answerF1"));
        var invalid = new Experiment("demo", "a", "b", 1, new Gate(0.5, null, null, null), List.of(unknown));
        assertThrows(IllegalArgumentException.class, () -> evaluator.evaluate(invalid));
    }

    @Test void nearestRankAndPairedResamplingAreReproducible() {
        var cases = IntStream.rangeClosed(1, 20).mapToObj(i -> new Sample("q"+i, "plan", "?", List.of("A"),
                List.of("100 GB"), abstain, new Run(List.of("A"), "100 GB", false, List.of("A"), i))).toList();
        var e = new Experiment("test", "a", "b", 3, null, cases);
        var report = evaluator.evaluate(e);
        assertEquals(19, report.metrics().get("p95Ms").candidate());
        assertNull(report.metrics().get("p95Ms").ci95());
        assertEquals(new Evaluator.Interval(1, 1), report.metrics().get("answerF1").ci95());
        assertEquals(report, evaluator.evaluate(e));
    }

    @Test void inclusiveGateAndFailureDetails() {
        var cases = List.of(question(good, bad));
        var boundary = new Experiment("test", "a", "b", 2, new Gate(.5, .5, .5, 120), cases);
        assertTrue(evaluator.evaluate(boundary).passed());
        var strict = new Experiment("test", "a", "b", 2, new Gate(.6, .6, .4, 119), cases);
        var failed = evaluator.evaluate(strict);
        assertFalse(failed.passed());
        assertEquals(4, failed.checks().stream().filter(c -> !c.passed()).count());
    }

    @Test void rejectsInvalidAnnotationsAndDuplicates() {
        var q = question(good, bad);
        assertThrows(IllegalArgumentException.class, () -> experiment(q, q).validate());
        var dup = new Run(List.of("A", "A"), "ok", false, List.of(), 1);
        assertThrows(IllegalArgumentException.class, () -> experiment(question(dup, good)).validate());
        var partial = new Sample("u", "x", "?", List.of("A"), List.of(), good, bad);
        assertThrows(IllegalArgumentException.class, () -> experiment(partial).validate());
        assertThrows(IllegalArgumentException.class, () -> experiment().validate());
    }
}
