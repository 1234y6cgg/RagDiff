package dev.ragdiff;

import io.lettuce.core.*;
import io.lettuce.core.api.StatefulRedisConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

@Component
final class BatchQueue implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(BatchQueue.class);
    private final Map<String,String> env;
    private final HistoryStore history;
    private final String key;
    final JobStore jobs;
    private final RedisClient client;
    private final StatefulRedisConnection<String,String> redis;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean closing;

    @org.springframework.beans.factory.annotation.Autowired
    BatchQueue(HistoryStore history) { this(history,System.getenv(),"ragdiff:jobs:v1:"+history.catalog()); }

    BatchQueue(HistoryStore history, Map<String,String> env, String key) {
        this.env = env;
        this.history = history;
        this.key = key;
        jobs = new JobStore(history);
        String host = env.getOrDefault("RAGDIFF_REDIS_HOST","").strip();
        if (host.isBlank()) {
            client = null;
            redis = null;
            return;
        }
        if (!history.enabled()) throw new IllegalArgumentException("启用 Redis 队列需要配置 MySQL");
        var uri = RedisURI.Builder.redis(host,Integer.parseInt(env.getOrDefault("RAGDIFF_REDIS_PORT","6379")))
                .withTimeout(Duration.ofSeconds(2));
        var password = env.getOrDefault("RAGDIFF_REDIS_PASSWORD","");
        if (!password.isEmpty()) uri.withPassword(password.toCharArray());
        client = RedisClient.create(uri.build());
        try {
            redis = client.connect();
        } catch (RuntimeException ex) {
            client.shutdown();
            throw ex;
        }
        worker.submit(this::loop);
    }

    boolean enabled() { return redis != null; }

    JobStore.Status submit(BatchRunner runner, String token) {
        return enqueue(jobs.submit(runner, token, config(runner.mode()), null));
    }

    JobStore.Status retry(String id) {
        var status = jobs.status(id);
        if (status == null) throw new NoSuchElementException();
        if (!status.retryable()) throw new JobStore.Conflict("只能补跑失败或取消的批次");
        var spec = jobs.spec(id);
        return enqueue(jobs.submit(build(spec),null,spec.config(),spec.id()));
    }

    private JobStore.Status enqueue(JobStore.Ticket ticket) {
        var status = jobs.status(ticket.id());
        if ("QUEUED".equals(status.phase())) {
            try { redis.sync().zadd(key,ticket.seq(),ticket.id()); }
            catch (RedisException ex) { LOG.warn("Redis 暂不可用，任务已保存，等待重新投递"); }
        }
        return status;
    }

    String config(String mode) {
        if ("DEMO".equals(mode)) return "DEMO";
        String target = env.get("RAGDIFF_BASELINE_URL")+"\n"+env.get("RAGDIFF_CANDIDATE_URL");
        if ("JUDGE".equals(mode) && !env.getOrDefault("RAGDIFF_JUDGES","").isBlank())
            target += "\npanel-v1\n"+env.get("RAGDIFF_JUDGES")+"\n"+Judge.VERSION;
        else if ("JUDGE".equals(mode)) target += "\n"+env.get("RAGDIFF_JUDGE_URL")+"\n"
                +env.get("RAGDIFF_JUDGE_MODEL")+"\n"+Judge.VERSION;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(target.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private BatchRunner build(JobStore.Spec spec) {
        if (!config(spec.mode()).equals(spec.config()))
            throw new JobStore.Conflict("服务地址或裁判配置已变化，请恢复原配置或重新提交");
        return "DEMO".equals(spec.mode()) ? new BatchRunner("DEMO",spec.plan(),null,null,null)
                : BatchRunner.live(spec.plan(),"JUDGE".equals(spec.mode()),env);
    }

    private void loop() {
        long nextRepair = 0;
        while (!closing) {
            try {
                var commands = redis.sync();
                if (System.currentTimeMillis() >= nextRepair) {
                    for (var task : jobs.ready()) commands.zadd(key,task.seq(),task.id());
                    nextRepair = System.currentTimeMillis()+3000;
                }
                var next = commands.zpopmin(key);
                if (next != null && next.hasValue()) {
                    execute(next.getValue());
                    continue;
                }
                Thread.sleep(250);
            } catch (InterruptedException ex) {
                if (closing) return;
            } catch (RuntimeException ex) {
                if (closing) return;
                LOG.warn("队列暂不可用，将重试 ({})",ex.getClass().getSimpleName());
                try { Thread.sleep(3000); } catch (InterruptedException ignored) { if (closing) return; }
            }
        }
    }

    private void execute(String id) {
        String owner = UUID.randomUUID().toString();
        if (!jobs.claim(id,owner)) return;
        Thread current = Thread.currentThread();
        // Never let a late heartbeat interrupt the next job on this thread.
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        var heartbeat = timer.scheduleWithFixedDelay(() -> {
            try { if (jobs.heartbeat(id,owner)) return; }
            catch (RuntimeException ignored) { /* stop dispatch on loss of ownership */ }
            synchronized (active) { if (active.get()) current.interrupt(); }
        },1,1,TimeUnit.SECONDS);
        try {
            var spec=jobs.workerSpec(id);
            try (var scope=new ProjectScope(spec.projectId())) {
                var runner = build(spec).resume(id,jobs.steps(id,owner));
                var result = runner.run();
                history.save(result,runner.plan(),owner);
            }
        } catch (InterruptedException ex) {
            // No terminal write. Expired leases are recovered from committed steps.
        } catch (IOException | RuntimeException ex) {
            LOG.warn("批次 {} 中断 ({})",id,ex.getClass().getSimpleName());
            if (!closing && !current.isInterrupted()) jobs.fail(id,owner);
        } finally {
            synchronized (active) { active.set(false); }
            heartbeat.cancel(false);
            Thread.interrupted();
        }
    }

    public void close() {
        closing = true;
        worker.shutdownNow();
        timer.shutdownNow();
        try { worker.awaitTermination(5,TimeUnit.SECONDS); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        if (redis != null) redis.close();
        if (client != null) client.shutdown();
    }
}
