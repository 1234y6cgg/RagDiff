package dev.ragdiff;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

final class BatchRunner {
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record Trace(String id, String side, int attempts, int elapsedMs, String error, Pipeline.Capture capture,
                 BatchPlan.Question unpairedQuestion, Experiment.Run unpairedRun) {
        Trace(String id,String side,int attempts,int elapsedMs,String error) {
            this(id,side,attempts,elapsedMs,error,null,null,null);
        }
    }
    record Result(String id, String mode, String name, int total, int paired, int concurrency, int timeoutMs,
                  int retries, int attempts, long elapsedMs, List<Trace> calls, Experiment experiment,
                  Evaluator.Report report, boolean passed, int exitCode,
                  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                  Lab.Recipe lab) {
        Result(String id, String mode, String name, int total, int paired, int concurrency, int timeoutMs,
               int retries, int attempts, long elapsedMs, List<Trace> calls, Experiment experiment,
               Evaluator.Report report, boolean passed, int exitCode) {
            this(id,mode,name,total,paired,concurrency,timeoutMs,retries,attempts,elapsedMs,calls,experiment,
                    report,passed,exitCode,null);
        }
    }
    record Progress(String id, String mode, String phase, int total, int completed, int failures,
                    int attempts, int judgeTotal, int judgeCompleted, long elapsedMs) {}

    interface Checkpoints {
        long previousMs();
        RagClient.Outcome call(int slot, Callable<RagClient.Outcome> work) throws Exception;
        Judge.Result review(int slot, Judge member, Callable<Judge.Result> work) throws Exception;
        void judging(int total);
    }

    final String id;
    private final Checkpoints checkpoints;
    private final String mode;
    private final BatchPlan plan;
    private final RagClient baseline;
    private final RagClient candidate;
    private final Judge judge;
    private final AtomicInteger completed = new AtomicInteger();
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicInteger attempts = new AtomicInteger();
    private final AtomicInteger judged = new AtomicInteger();
    private volatile int judgeTotal;
    private volatile String phase = "QUEUED";
    private final long start = System.nanoTime();

    BatchRunner(String mode, BatchPlan plan, RagClient baseline, RagClient candidate, Judge judge) {
        this(UUID.randomUUID().toString(), mode, plan, baseline, candidate, judge, null);
    }

    private BatchRunner(String id, String mode, BatchPlan plan, RagClient baseline, RagClient candidate,
                        Judge judge, Checkpoints checkpoints) {
        plan.validate(judge != null);
        this.id = id;
        this.checkpoints = checkpoints;
        this.mode = mode;
        this.plan = plan;
        this.baseline = baseline;
        this.candidate = candidate;
        this.judge = judge;
    }

    static BatchRunner live(BatchPlan plan, boolean withJudge, Map<String, String> env) {
        return new BatchRunner(withJudge ? "JUDGE" : "LIVE", plan, RagClient.configured(env,"BASELINE"),
                RagClient.configured(env,"CANDIDATE"), withJudge ? new JudgeConfig(env).create() : null);
    }

    static BatchRunner demo(Integer concurrency) throws IOException {
        return new BatchRunner("DEMO", DemoRag.plan(concurrency), null, null, null);
    }

    BatchPlan plan() { return plan; }
    String mode() { return mode; }

    BatchRunner resume(String jobId, Checkpoints steps) {
        return new BatchRunner(jobId, mode, plan, baseline, candidate, judge, steps);
    }

    Progress progress(String state, Long duration) {
        return new Progress(id, mode, state == null ? phase : state, plan.cases().size() * 2,
                completed.get(), failures.get(), attempts.get(), judgeTotal, judged.get(),
                duration == null ? elapsed() : duration);
    }

    Result run() throws IOException, InterruptedException {
        phase = "CALLING";
        try (var mock = mode.equals("DEMO") ? new DemoRag() : null) {
            var a = mock == null ? baseline : mock.client("baseline");
            var b = mock == null ? candidate : mock.client("candidate");
            var tasks = new ArrayList<Callable<RagClient.Outcome>>();
            for (var q : plan.cases()) {
                int index = tasks.size();
                tasks.add(() -> call(a, q, index));
                tasks.add(() -> call(b, q, index + 1));
            }
            return combine(parallel(tasks, plan.concurrency()));
        }
    }

    private RagClient.Outcome call(RagClient client, BatchPlan.Question q, int index) throws Exception {
        Callable<RagClient.Outcome> work = () -> client.call(q, plan, id + "-" + index, judge != null, attempts);
        var out = checkpoints == null ? work.call() : checkpoints.call(index, work);
        if (out.error() != null) failures.incrementAndGet();
        completed.incrementAndGet();
        return out;
    }

    Result runLab(LabIndex a, LabIndex b, Dataset snapshot) throws IOException, InterruptedException {
        var tasks = new ArrayList<Callable<RagClient.Outcome>>();
        for (var q : plan.cases()) {
            // The indices see only the question. Labels are joined after both runs.
            tasks.add(() -> a.query(q.question(), plan.k()).outcome());
            tasks.add(() -> b.query(q.question(), plan.k()).outcome());
        }
        var values = parallel(tasks, plan.concurrency());
        failures.set((int) values.stream().filter(v -> v.error()!=null).count());
        var r = combine(values);
        return new Result(id,mode,r.name,r.total,r.paired,r.concurrency,r.timeoutMs,r.retries,r.attempts,
                r.elapsedMs,r.calls,r.experiment,r.report,r.passed,r.exitCode,Lab.recipe(snapshot,a,b,plan.k(),r.experiment));
    }

    private Result combine(List<RagClient.Outcome> calls) throws InterruptedException, IOException {
        var traces = new ArrayList<Trace>();
        var paired = new ArrayList<Experiment.Sample>();
        var slots = new ArrayList<Integer>();
        for (int i = 0; i < calls.size(); i++) {
            var out = calls.get(i);
            var q = plan.cases().get(i / 2);
            traces.add(new Trace(q.id(), i % 2 == 0 ? "baseline" : "candidate",
                    out.attempts(), out.elapsedMs(), out.error(),out.capture(),
                    out.run()==null ? q : null, calls.get(i^1).run()==null ? out.run() : null));
            if (i % 2 == 1 && out.run() != null && calls.get(i - 1).run() != null) {
                paired.add(q.pair(calls.get(i - 1).run(), out.run()));
                slots.add(i - 1);
            }
        }

        Experiment experiment = null;
        Evaluator.Report report = null;
        if (!paired.isEmpty()) {
            experiment = new Experiment(plan.name(), plan.baseline(), plan.candidate(), plan.k(), plan.gate(), paired);
            var judgments = judge == null ? null : assess(paired, slots, calls);
            phase = "SCORING";
            report = new Evaluator().aggregate(experiment, judge, judgments);
            var checks = new ArrayList<>(report.checks());
            checks.add(new Evaluator.Check("ragErrors", 0, (double) failures.get(), failures.get() == 0));
            report = new Evaluator.Report(report.name(), report.baseline(), report.candidate(), report.k(),
                    report.metrics(), report.rows(), checks, report.passed() && failures.get() == 0, report.judge());
            // The full report retains the failed checks. A standalone replay of just the
            // surviving pairs cannot require metrics that have no answerable questions.
            if (plan.gate() != null && paired.stream().noneMatch(Experiment.Sample::answerable)) {
                var g = plan.gate();
                var replayGate = new Experiment.Gate(null, null, null, g.maxP95Ms(),
                        g.minFaithfulness(), g.minRelevance(), g.maxHallucinationRate());
                experiment = new Experiment(plan.name(), plan.baseline(), plan.candidate(), plan.k(), replayGate, paired);
            }
        }
        int code = report == null || failures.get() > 0 ? 4 : report.judge() != null && report.judge().errors() > 0 ? 3
                : report.passed() ? 0 : 2;
        return new Result(id, mode, plan.name(), plan.cases().size(), paired.size(), plan.concurrency(),
                plan.timeoutMs(), plan.retries(), traces.stream().mapToInt(Trace::attempts).sum(),
                elapsed() + (checkpoints == null ? 0 : checkpoints.previousMs()),
                traces, experiment, report, code == 0, code);
    }

    private List<Judge.Pair> assess(List<Experiment.Sample> paired, List<Integer> slots, List<RagClient.Outcome> calls) throws IOException, InterruptedException {
        int models = judge.members().size();
        judgeTotal = paired.size() * 2 * models;
        if (checkpoints != null) checkpoints.judging(judgeTotal);
        phase = "JUDGING";
        var tasks = new ArrayList<Callable<Judge.Result>>();
        for (int i = 0; i < paired.size(); i++) {
            var s = paired.get(i);
            // Always key by original plan order. A retry can restore previously missing pairs.
            int first = slots.get(i);
            for (int side=0;side<2;side++) {
                var run = side==0 ? s.baseline() : s.candidate();
                for (int m=0;m<models;m++) {
                    // Model zero retains the v0.5 key. Each model has its own range and circuit breaker.
                    int slot = first + side + m * 2 * Judge.MAX_CASES;
                    Judge member = judge.members().get(m);
                    var capture=calls.get(first+side).capture();
                    tasks.add(() -> {
                        Callable<Judge.Result> work = () -> member.review(s.question(),run,capture==null ? null : capture.traceId());
                        Judge.Result result = checkpoints == null ? work.call() : checkpoints.review(slot,member,work);
                        judged.incrementAndGet();
                        return result;
                    });
                }
            }
        }
        var results = parallel(tasks, Math.min(plan.concurrency(), 4));
        var pairs = new ArrayList<Judge.Pair>();
        for (int i=0;i<results.size();i+=2*models)
            pairs.add(new Judge.Pair(Judge.Result.combine(results.subList(i,i+models)),
                    Judge.Result.combine(results.subList(i+models,i+2*models))));
        return pairs;
    }

    // invokeAll preserves submission order and cancels unfinished futures when interrupted.
    private static <T> List<T> parallel(List<Callable<T>> tasks, int concurrency)
            throws InterruptedException, IOException {
        var pool = Executors.newFixedThreadPool(Math.min(concurrency, tasks.size()));
        try {
            var values = new ArrayList<T>();
            for (var future : pool.invokeAll(tasks)) values.add(future.get());
            return values;
        } catch (ExecutionException ex) {
            throw new IOException("批次执行异常", ex.getCause());
        } finally {
            pool.shutdownNow();
        }
    }

    long elapsed() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start); }
}
