package dev.ragdiff;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.util.*;
import java.util.function.ToDoubleFunction;

/** A single judge run. Scores are derived locally from verifiable model output. */
public final class Judge {
    static final String VERSION = "grounding-v1";
    static final int MAX_CASES = 50;

    public enum Label { SUPPORTED, CONTRADICTED, UNSUPPORTED }
    public record Claim(String text, Label label, String documentId, String quote, String reason) {}
    public record Verdict(int relevance, String reason, List<Claim> claims) {}
    public record Evidence(String question, String answer, Map<String, String> contexts) {}
    public record Pair(Result baseline, Result candidate) {}
    public record Totals(int scored, int abstained, int errors, int flagged,
                         Double faithfulness, Double relevance, Double hallucinationRate) {}
    public record Summary(String mode, String model, String rubric, Totals baseline, Totals candidate, int paired,
                          Panel.Analysis analysis) {
        public int errors() {
            if (analysis == null) return baseline.errors + candidate.errors;
            return analysis.models().stream().mapToInt(m -> m.baseline().errors()+m.candidate().errors()).sum();
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Result(String status, Verdict verdict, String error, Double faithfulness,
                         Double relevance, Double hallucinationRate, Panel.Tokens tokens, List<Result> others,
                         Pipeline.Review timing) {
        public Result(String status,Verdict verdict,String error,Double faithfulness,Double relevance,
                      Double hallucinationRate,Panel.Tokens tokens,List<Result> others) {
            this(status,verdict,error,faithfulness,relevance,hallucinationRate,tokens,others,null);
        }
        Result at(int index) { return index == 0 ? this : others.get(index-1); }

        static Result combine(List<Result> results) {
            var first = results.get(0);
            if (results.size()==1) return first;
            return new Result(first.status,first.verdict,first.error,first.faithfulness,first.relevance,
                    first.hallucinationRate,first.tokens,List.copyOf(results.subList(1,results.size())),first.timing);
        }

        Result reused() {
            return new Result(status,verdict,error,faithfulness,relevance,hallucinationRate,
                    tokens == null ? null : new Panel.Tokens(null,null,true),others,timing);
        }

        boolean ok() { return verdict != null; }

        void addScores(Map<String, Double> scores) {
            scores.put("faithfulness", faithfulness);
            scores.put("relevance", relevance);
            scores.put("hallucinationRate", hallucinationRate);
        }

        List<String> addSignals(List<String> original) {
            var signals = new ArrayList<>(original);
            if (error != null || others != null && others.stream().anyMatch(r -> r.error != null)) signals.add("JUDGE_ERROR");
            if (ok()) {
                if (relevance < 0.5) signals.add("LOW_RELEVANCE");
                if (hallucinationRate > 0) signals.add("HALLUCINATION_RISK");
                for (Label label : List.of(Label.CONTRADICTED, Label.UNSUPPORTED)) {
                    if (verdict.claims.stream().anyMatch(c -> c.label == label)) signals.add(label.name());
                }
            }
            return signals;
        }
    }

    @FunctionalInterface
    interface Client {
        Verdict request(Evidence evidence) throws IOException, InterruptedException;
        default Verdict request(Evidence evidence, Meter meter) throws IOException, InterruptedException {
            return request(evidence);
        }
    }

    private final String mode;
    static final class Meter {
        Panel.Tokens tokens = Panel.Tokens.UNKNOWN;
        String traceId,spanId;
    }

    final String model;
    final Panel.Rate rate;
    private final List<Judge> members;
    private final Client client;
    private final java.util.concurrent.atomic.AtomicInteger consecutiveFailures = new java.util.concurrent.atomic.AtomicInteger();

    Judge(String mode, String model, Client client) {
        this(mode,model,client,Panel.Rate.UNKNOWN,List.of());
    }

    Judge(String mode, String model, Client client, Panel.Rate rate, List<Judge> peers) {
        this.rate = rate;
        var all = new ArrayList<Judge>();
        all.add(this);
        all.addAll(peers);
        members = List.copyOf(all);
        this.mode = mode;
        this.model = model;
        this.client = client;
    }

    static void preflight(Experiment e) {
        if (e.cases().size() > MAX_CASES) throw new IllegalArgumentException("裁判每批最多 50 题，请分批评估");
        int answers = 0;
        for (var s : e.cases()) {
            for (var run : List.of(s.baseline(), s.candidate())) {
                if (run.abstained()) continue;
                if (run.contexts() == null || (run.contexts().isEmpty() && !run.retrieved().isEmpty())) {
                    throw new IllegalArgumentException(s.id() + " 缺少 contexts，请提供生成时使用的文档原文");
                }
                answers++;
            }
        }
        if (answers == 0) throw new IllegalArgumentException("全部记录都已拒答，没有可评审的回答");
    }

    List<Judge> members() { return members; }

    Pair assess(Experiment.Sample s) {
        return new Pair(assess(s.question(),s.baseline()),assess(s.question(),s.candidate()));
    }

    private Result assess(String question, Experiment.Run run) {
        return Result.combine(members.stream().map(j -> j.review(question,run)).toList());
    }

    Result review(String question, Experiment.Run run) {
        return review(question,run,null);
    }

    Result review(String question, Experiment.Run run,String traceId) {
        var meter=new Meter();
        if (traceId==null) return assessOne(question,run,meter);
        meter.traceId=traceId;
        meter.spanId=Pipeline.span();
        long started=System.currentTimeMillis(),start=System.nanoTime();
        var r=assessOne(question,run,meter);
        if (r.tokens==null) return r;
        var timing=new Pipeline.Review(traceId,meter.spanId,started,(int)((System.nanoTime()-start)/1000000));
        return new Result(r.status,r.verdict,r.error,r.faithfulness,r.relevance,r.hallucinationRate,r.tokens,r.others,timing);
    }

    private Result assessOne(String question, Experiment.Run run,Meter meter) {
        if (run.abstained()) return new Result("ABSTAINED", null, null, null, null, null, null, null);
        if (consecutiveFailures.get() >= 3) return failure(null, "因上游请求失败，已停止后续调用");
        var evidence = new Evidence(question, run.answer(), run.contexts());
        try {
            Verdict v = client.request(evidence, meter);
            validate(v, evidence);
            consecutiveFailures.updateAndGet(n -> n >= 3 ? n : 0);
            long supported = v.claims.stream().filter(c -> c.label == Label.SUPPORTED).count();
            return new Result("OK", v, null, (double) supported / v.claims.size(),
                    v.relevance / 4.0, supported == v.claims.size() ? 0.0 : 1.0, meter.tokens, null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            consecutiveFailures.set(3);
            return failure(meter, "评审被中断");
        } catch (ChatJudge.HttpFailure ex) {
            consecutiveFailures.incrementAndGet();
            if (ex.status == 401 || ex.status == 403 || ex.status == 429) consecutiveFailures.set(3);
            return failure(meter, "模型服务返回 HTTP " + ex.status);
        } catch (java.net.http.HttpTimeoutException ex) {
            consecutiveFailures.incrementAndGet();
            return failure(meter, "裁判请求超时");
        } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException ex) {
            consecutiveFailures.incrementAndGet();
            return failure(meter, "输出格式、评分范围或证据原文未通过校验");
        } catch (IOException ex) {
            consecutiveFailures.incrementAndGet();
            return failure(meter, "无法获得有效的模型响应");
        }
    }

    private Result failure(Meter meter, String message) {
        return new Result("ERROR", null, message, null, null, null, meter == null ? null : meter.tokens, null);
    }

    static void validate(Verdict v, Evidence evidence) {
        if (v == null || v.relevance < 0 || v.relevance > 4 || invalid(v.reason, 600)
                || v.claims == null || v.claims.isEmpty() || v.claims.size() > 32) {
            throw new IllegalArgumentException("Invalid verdict");
        }
        var seen = new HashSet<String>();
        for (Claim c : v.claims) {
            if (c == null || c.label == null || invalid(c.text, 2000) || invalid(c.reason, 600)
                    || !evidence.answer.contains(c.text) || !seen.add(c.text.strip())) {
                throw new IllegalArgumentException("Invalid claim");
            }
            if (c.label == Label.UNSUPPORTED) {
                if (!"".equals(c.documentId) || !"".equals(c.quote)) {
                    throw new IllegalArgumentException("Unexpected citation");
                }
            } else if (invalid(c.documentId, 200) || invalid(c.quote, 1500)
                    || !evidence.contexts.getOrDefault(c.documentId, "").contains(c.quote)) {
                throw new IllegalArgumentException("Unknown evidence");
            }
        }
    }

    private static boolean invalid(String value, int limit) {
        return value == null || value.isBlank() || value.length() > limit;
    }

    Summary summarize(List<Pair> pairs) {
        var analysis = Panel.analyze(members,pairs);
        var primary = analysis.models().get(0);
        return new Summary(mode,model,VERSION,primary.baseline(),primary.candidate(),
                (int) pairs.stream().filter(p -> p.baseline.ok() && p.candidate.ok()).count(),analysis);
    }

    static Totals totals(List<Result> results) {
        var scored = results.stream().filter(Result::ok).toList();
        int errors = (int) results.stream().filter(r -> r.error != null).count();
        int flagged = (int) scored.stream().filter(r -> r.hallucinationRate > 0).count();
        return new Totals(scored.size(), results.size() - scored.size() - errors, errors, flagged,
                mean(scored, Result::faithfulness), mean(scored, Result::relevance), mean(scored, Result::hallucinationRate));
    }

    private static Double mean(List<Result> scored, ToDoubleFunction<Result> metric) {
        return scored.isEmpty() ? null : scored.stream().mapToDouble(metric).average().orElseThrow();
    }
}
