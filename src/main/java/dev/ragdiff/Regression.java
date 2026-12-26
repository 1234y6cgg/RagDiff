package dev.ragdiff;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Identical rules for queued runs and CI batch artifacts. */
final class Regression {
    private static final Set<String> METRICS = Set.of("recall","precision","mrr","ndcg","citationRecall",
            "citationPrecision","answerF1","exactMatch","abstention","p95Ms","faithfulness","relevance","hallucinationRate");
    static final Set<String> JUDGED = Set.of("faithfulness","relevance","hallucinationRate");
    record Rule(String metric, Double limit, Double maxRegression) {}
    record Policy(List<Rule> rules) {
        Policy {
            if (rules == null || rules.isEmpty()) throw new IllegalArgumentException("请至少设置一条规则");
            var seen = new HashSet<String>();
            for (var r : rules) {
                if (r == null || r.metric == null || !METRICS.contains(r.metric) || !seen.add(r.metric))
                    throw new IllegalArgumentException("指标未知或重复");
                double max = r.metric.equals("p95Ms") ? Double.MAX_VALUE : 1;
                if (r.limit == null && r.maxRegression == null || invalid(r.limit,max) || invalid(r.maxRegression,max))
                    throw new IllegalArgumentException("请填写阈值或允许退化量，比例为 0–1，延迟为非负毫秒");
            }
            rules = List.copyOf(rules);
        }
        private static boolean invalid(Double n,double max) {
            return n != null && (!Double.isFinite(n) || n < 0 || n > max);
        }
    }

    record Check(String metric, String source, Double actual, Double reference, String operator,
                 Double threshold, boolean passed) {}
    record Decision(String status, List<Check> checks, List<String> issues) {
        static Decision error(String message) { return new Decision("ERROR",List.of(),List.of(message)); }
    }

    static Decision decide(Policy policy, BatchRunner.Result result, Map<String,HistoryAnalysis.Score> previous)
            throws IOException {
        if (!complete(result)) return Decision.error("评测未完整执行，或有 RAG / 裁判调用失败");
        var report = result.report();
        var checks = new ArrayList<Check>();
        var issues = new ArrayList<String>();
        var scores = scores(result);
        for (var rule : policy.rules) {
            String key = rule.metric;
            var score = scores.get(key);
            if (score == null || score.count() < 1 || !Double.isFinite(score.candidate())
                    || !Double.isFinite(score.baseline())) {
                issues.add(key+" 缺少有效配对样本");
                continue;
            }
            boolean lower = key.equals("p95Ms") || key.equals("hallucinationRate");
            if (rule.limit != null) check(checks,key,"LIMIT",score.candidate(),null,rule.limit,lower);
            if (rule.maxRegression != null) {
                double tolerance = (lower ? 1 : -1) * rule.maxRegression;
                check(checks,key,"BASELINE",score.candidate(),score.baseline(),score.baseline()+tolerance,lower);
                if (previous != null) {
                    var prior = previous.get(key);
                    if (prior == null || !score.cohort().equals(prior.cohort()) || prior.count()!=score.count()
                            || !Double.isFinite(prior.candidate())) {
                        issues.add(key+" 与参考批次的题集、K、样本或裁判不可比");
                    } else {
                        check(checks,key,"PREVIOUS",score.candidate(),prior.candidate(),prior.candidate()+tolerance,lower);
                    }
                }
            }
        }
        for (var c : report.checks()) if (!c.passed()) issues.add("原题集门禁未通过 · "+c.rule());
        boolean pass = result.exitCode()==0 && result.passed() && report.passed()
                && issues.isEmpty() && checks.stream().allMatch(Check::passed);
        if (!pass && issues.isEmpty() && checks.stream().allMatch(Check::passed)) issues.add("原批次未通过");
        return new Decision(pass ? "PASS" : "BLOCK",checks,issues);
    }

    private static void check(List<Check> out, String key, String source, double actual, Double reference,
                              double threshold, boolean lower) {
        out.add(new Check(key,source,actual,reference,lower ? "<=" : ">=",threshold,
                lower ? actual<=threshold+1e-12 : actual+1e-12>=threshold));
    }

    static Map<String,HistoryAnalysis.Score> scores(BatchRunner.Result r) throws IOException {
        return HistoryAnalysis.scores(r,HistoryAnalysis.suite(r,null));
    }

    private static boolean complete(BatchRunner.Result r) {
        return r != null && r.total()>0 && r.total()==r.paired() && (r.exitCode()==0 || r.exitCode()==2)
                && r.experiment()!=null && r.experiment().cases().size()==r.total()
                && r.report()!=null && r.report().rows().size()==r.total()
                && r.calls()!=null && r.calls().size()==2*r.total() && r.calls().stream().noneMatch(c->c.error()!=null)
                && (!"JUDGE".equals(r.mode()) || r.report().judge()!=null)
                && (r.report().judge()==null || r.report().judge().errors()==0);
    }

    static int cli(String[] args, PrintStream out, PrintStream err) {
        if (args.length!=4 && args.length!=5) {
            err.println("Usage: gate POLICY.json BATCH.json [PREVIOUS.json] DECISION.json");
            return 1;
        }
        try (var stream=Files.newInputStream(Path.of(args[1]))) {
            var policy=Input.read(stream,Policy.class);
            var batch=Input.JSON.readValue(Path.of(args[2]).toFile(),BatchRunner.Result.class);
            Map<String,HistoryAnalysis.Score> prior=null;
            if (args.length==5) {
                var ref=Input.JSON.readValue(Path.of(args[3]).toFile(),BatchRunner.Result.class);
                if (!complete(ref) || ref.exitCode()!=0 || !ref.passed() || !ref.report().passed())
                    throw new IllegalArgumentException("参考批次必须完整且通过");
                prior=scores(ref);
            }
            var decision=decide(policy,batch,prior);
            Files.write(Path.of(args[args.length-1]),Input.JSON.writerWithDefaultPrettyPrinter()
                    .writeValueAsBytes(decision),StandardOpenOption.CREATE_NEW);
            out.println("Quality gate "+decision.status);
            for (var check : decision.checks) if (!check.passed) out.println(check);
            decision.issues.forEach(out::println);
            return decision.status.equals("PASS") ? 0 : decision.status.equals("BLOCK") ? 2 : 1;
        } catch (IOException | RuntimeException ex) {
            err.println("门禁执行失败，请检查策略、批次文件和输出路径 ("+ex.getClass().getSimpleName()+")");
            return 1;
        }
    }
}
