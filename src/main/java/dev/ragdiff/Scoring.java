package dev.ragdiff;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

import dev.ragdiff.Experiment.Run;
import dev.ragdiff.Experiment.Sample;

final class Scoring {
    private static final Pattern TOKEN = Pattern.compile("\\p{IsHan}|[\\p{L}\\p{N}&&[^\\p{IsHan}]]+");
    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");
    private static final Pattern NUMBER = Pattern.compile("[+-]?[0-9]+(?:\\.[0-9]+)?%?");

    private Scoring() {}

    static Map<String, Double> score(Sample sample, Run run, int k) {
        var scores = new LinkedHashMap<String, Double>();
        scores.put("latencyMs", (double) run.latencyMs());
        if (!sample.answerable()) {
            scores.put("abstention", run.abstained() ? 1.0 : 0.0);
            return scores;
        }

        var gold = new HashSet<>(sample.relevant());
        int hits = 0;
        double rr = 0, dcg = 0, ideal = 0;
        for (int rank = 1; rank <= k; rank++) {
            double discount = 1 / Math.log(rank + 1);
            if (rank <= gold.size()) ideal += discount;
            if (rank <= run.retrieved().size() && gold.contains(run.retrieved().get(rank - 1))) {
                hits++;
                if (hits == 1) rr = 1.0 / rank;
                dcg += discount;
            }
        }
        scores.put("recall", (double) hits / gold.size());
        scores.put("precision", (double) hits / k);
        scores.put("mrr", rr);
        scores.put("ndcg", dcg / ideal);

        // The answer was produced from the logged context. Changing K only re-scores retrieval.
        var context = new HashSet<>(run.retrieved());
        long valid = run.citations().stream().filter(context::contains).filter(gold::contains).count();
        scores.put("citationRecall", (double) valid / gold.size());
        scores.put("citationPrecision", run.citations().isEmpty() ? 0.0 : (double) valid / run.citations().size());

        double best = 0;
        boolean exact = false;
        if (!run.abstained()) {
            var prediction = tokens(run.answer());
            String answer = normalize(run.answer());
            for (String ref : sample.references()) {
                exact |= normalize(ref).equals(answer);
                best = Math.max(best, f1(prediction, tokens(ref)));
            }
        }
        scores.put("answerF1", best);
        scores.put("exactMatch", exact ? 1.0 : 0.0);
        return scores;
    }

    // Review hints only. They do not change scores or imply a root cause.
    static List<String> signals(Sample sample, Run run, Map<String, Double> scores) {
        var signals = new ArrayList<String>();
        if (!sample.answerable()) {
            if (!run.abstained()) signals.add("MISSING_ABSTENTION");
            return signals;
        }
        if (scores.get("recall") == 0) signals.add("NO_HIT_AT_K");
        else if (scores.get("recall") < 1) signals.add("PARTIAL_HIT_AT_K");
        if (run.abstained()) {
            signals.add("UNEXPECTED_ABSTENTION");
        } else {
            if (run.citations().isEmpty()) signals.add("NO_CITATION");
            else if (scores.get("citationPrecision") < 1) signals.add("INVALID_CITATION");
            var predicted = numbers(run.answer());
            if (sample.references().stream().map(Scoring::numbers).noneMatch(predicted::equals)) {
                signals.add("NUMBER_MISMATCH");
            }
        }
        return signals;
    }

    private static List<String> numbers(String text) {
        return NUMBER.matcher(normalize(text)).results().map(m -> m.group()).sorted().toList();
    }

    private static String normalize(String text) {
        String folded = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return SPACE.matcher(folded).replaceAll(" ").strip();
    }

    static List<String> tokens(String text) {
        var matcher = TOKEN.matcher(normalize(text));
        var result = new ArrayList<String>();
        while (matcher.find()) result.add(matcher.group());
        return result;
    }

    static double f1(List<String> answer, List<String> reference) {
        var remaining = new HashMap<String, Integer>();
        reference.forEach(t -> remaining.merge(t, 1, Integer::sum));
        int overlap = 0;
        for (String token : answer) {
            int count = remaining.getOrDefault(token, 0);
            if (count > 0) {
                overlap++;
                remaining.put(token, count - 1);
            }
        }
        return overlap == 0 ? 0 : 2.0 * overlap / (answer.size() + reference.size());
    }
}
