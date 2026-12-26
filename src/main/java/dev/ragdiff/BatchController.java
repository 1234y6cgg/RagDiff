package dev.ragdiff;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.*;

@RestController
@RequestMapping("/api/batches")
public class BatchController {
    private final HistoryStore history;
    private final BatchQueue queue;

    BatchController() { this(new HistoryStore(Map.of()),null); }

    @org.springframework.beans.factory.annotation.Autowired
    public BatchController(HistoryStore history, BatchQueue queue) { this.history = history; this.queue = queue; }
    private boolean queued() { return queue != null && queue.enabled(); }
    private final ScheduledExecutorService expiry = Executors.newSingleThreadScheduledExecutor();
    private Job latest;

    private final class Job implements Runnable {
        final BatchRunner runner;
        final Thread thread;
        String state;
        Long duration;
        BatchRunner.Result result;

        Job(BatchRunner runner) {
            this.runner = runner;
            thread = new Thread(this, "ragdiff-batch");
            thread.setDaemon(true);
        }

        public void run() {
            try {
                var value = runner.run();
                synchronized (BatchController.this) {
                    if ("CANCELLING".equals(state)) { finish("CANCELLED", null); return; }
                    state = "SAVING";
                }
                try {
                    history.save(value, runner.plan());
                } catch (HistoryStore.Unavailable ex) {
                    finish("SAVE_FAILED", value);
                    return;
                }
                finish("DONE", value);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                finish("CANCELLED", null);
            } catch (IOException | RuntimeException ex) {
                finish("FAILED", null);
            }
        }

        private void finish(String terminal, BatchRunner.Result value) {
            synchronized (BatchController.this) {
                if ("CANCELLING".equals(state)) terminal = "CANCELLED";
                result = value;
                duration = runner.elapsed();
                state = terminal;
                scheduleExpiry(runner.id);
            }
        }

        void cancel() {
            if (duration == null && !"SAVING".equals(state)) {
                state = "CANCELLING";
                thread.interrupt();
            }
        }
    }

    // Keep only the token in the timer so replaced batches can be garbage collected.
    private void scheduleExpiry(String id) {
        if (!expiry.isShutdown()) expiry.schedule(() -> expire(id), 30, TimeUnit.MINUTES);
    }

    private synchronized void expire(String id) {
        if (matches(id)) latest = null;
    }

    @GetMapping("/config")
    Map<String, Object> config() {
        var env = System.getenv();
        String judge = "";
        try {
            var info = new JudgeConfig(env).info();
            judge = info.count()+" 个模型 "+info.model()+" @ "+info.host();
        } catch (IllegalArgumentException ignored) { /* Optional judge. */ }
        try {
            return Map.of("queue", queued(), "enabled", true, "baseline", RagClient.configured(env, "BASELINE").host(),
                    "candidate", RagClient.configured(env, "CANDIDATE").host(), "judge", judge);
        } catch (IllegalArgumentException ex) {
            return Map.of("queue", queued(), "enabled", false, "message", ex.getMessage());
        }
    }

    @PostMapping("/demo")
    ResponseEntity<?> demo(@RequestParam(required = false) Integer concurrency,
                           @RequestHeader(value="Idempotency-Key",required=false) String token) throws IOException {
        return start(BatchRunner.demo(concurrency),token);
    }

    @PostMapping(value = "/run", consumes = "application/json")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,
            content=@io.swagger.v3.oas.annotations.media.Content(mediaType="application/json",
                    schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=BatchPlan.class)))
    ResponseEntity<?> run(HttpServletRequest request, @RequestParam(defaultValue = "false") boolean judge)
            throws IOException {
        return start(BatchRunner.live(Input.read(request.getInputStream(), BatchPlan.class), judge, System.getenv()),
                request.getHeader("Idempotency-Key"));
    }

    @GetMapping("/queue")
    ResponseEntity<?> list() {
        return ResponseEntity.ok().header("Cache-Control","no-store").body(queued()?queue.jobs.list(null):java.util.List.of());
    }

    @PostMapping("/{id}/retry")
    ResponseEntity<?> retry(@PathVariable String id) {
        if (!queued()) throw new JobStore.Conflict("请先启用 Redis 队列");
        try { return ResponseEntity.accepted().body(queue.retry(id)); }
        catch (java.util.NoSuchElementException ex) { return ResponseEntity.notFound().build(); }
    }

    @ExceptionHandler(JobStore.Conflict.class)
    ResponseEntity<?> conflict(JobStore.Conflict ex) {
        return ResponseEntity.status(409).body(Map.of("error",ex.getMessage()));
    }

    @ExceptionHandler(HistoryStore.Unavailable.class)
    ResponseEntity<?> unavailable(HistoryStore.Unavailable ex) {
        return ResponseEntity.status(503).body(Map.of("error",ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
    }

    private synchronized ResponseEntity<?> start(BatchRunner runner,String token) {
        if (queued()) return ResponseEntity.accepted().body(queue.submit(runner,token));
        if (latest != null && latest.duration == null) {
            return ResponseEntity.status(409).body(Map.of("error", "已有批次正在执行，请稍后再试"));
        }
        latest = new Job(runner);
        latest.thread.start();
        return ResponseEntity.accepted().body(runner.progress(null, null));
    }

    private boolean matches(String id) { return latest != null && latest.runner.id.equals(id); }

    @GetMapping("/{id}")
    synchronized ResponseEntity<?> status(@PathVariable String id) {
        if (queued()) {
            var job = queue.jobs.status(id);
            if (job != null) return ResponseEntity.ok().header("Cache-Control","no-store").body(job);
        }
        if (!matches(id)) {
            var saved = historical(id);
            if (saved == null) return ResponseEntity.notFound().build();
            int errors = (int) saved.calls().stream().filter(t -> t.error() != null).count();
            int n = saved.calls().size();
            var summary = saved.report()==null ? null : saved.report().judge();
            int judged = summary==null ? 0 : saved.paired()*2*(summary.analysis()==null?1:summary.analysis().models().size());
            return ResponseEntity.ok(new BatchRunner.Progress(id,saved.mode(),"DONE",n,n,errors,
                    saved.attempts(),judged,judged,saved.elapsedMs()));
        }
        return ResponseEntity.ok(latest.runner.progress(latest.state, latest.duration));
    }

    @GetMapping("/{id}/result")
    synchronized ResponseEntity<?> result(@PathVariable String id) {
        if (queued()) {
            var job = queue.jobs.status(id);
            if (job != null && !"DONE".equals(job.phase())) return conflict(new JobStore.Conflict("此批次没有可用结果"));
        }
        if (!matches(id)) {
            var saved = historical(id);
            if (saved == null) return ResponseEntity.notFound().build();
            return ResponseEntity.ok().header("Cache-Control","no-store").body(saved);
        }
        if (latest.result == null) return ResponseEntity.status(409).body(Map.of("error", "此批次没有可用结果"));
        return ResponseEntity.ok().header("Cache-Control","no-store").body(latest.result);
    }

    synchronized BatchRunner.Result snapshot(String id) {
        if (matches(id) && latest.result!=null) return latest.result;
        if (history.enabled()) return history.result(id);
        throw new java.util.NoSuchElementException();
    }

    private BatchRunner.Result historical(String id) {
        if (!history.enabled()) return null;
        try {
            var saved = history.result(id);
            return saved.calls().isEmpty() ? null : saved;
        } catch (java.util.NoSuchElementException ex) { return null; }
    }

    @DeleteMapping("/{id}")
    synchronized ResponseEntity<?> cancel(@PathVariable String id) {
        if (queued()) {
            if (queue.jobs.status(id) == null) return ResponseEntity.notFound().build();
            queue.jobs.cancel(id);
            return status(id);
        }
        if (!matches(id)) return ResponseEntity.notFound().build();
        latest.cancel();
        return status(id);
    }

    @PreDestroy
    synchronized void shutdown() {
        if (latest != null) latest.cancel();
        expiry.shutdownNow();
    }
}
