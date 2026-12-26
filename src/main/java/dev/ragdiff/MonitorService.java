package dev.ragdiff;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import static dev.ragdiff.MonitorStore.*;

@Component
final class MonitorService implements AutoCloseable {
    final MonitorStore store;
    final Webhook hook;
    private final BatchQueue queue;
    private final HistoryStore history;
    private final DatasetStore datasets;
    private final Map<String,String> env;
    private final ScheduledExecutorService timers=Executors.newScheduledThreadPool(2);

    @org.springframework.beans.factory.annotation.Autowired
    MonitorService(HistoryStore history, BatchQueue queue, DatasetStore datasets) {
        this(history,queue,datasets,System.getenv());
        if (enabled()) {
            timers.scheduleWithFixedDelay(()->safe(this::tick),1,3,TimeUnit.SECONDS);
            timers.scheduleWithFixedDelay(()->safe(this::deliver),1,1,TimeUnit.SECONDS);
        }
    }

    MonitorService(HistoryStore history, BatchQueue queue, DatasetStore datasets, Map<String,String> env) {
        this.history=history;
        this.queue=queue;
        this.datasets=datasets;
        this.env=env;
        store=new MonitorStore(history);
        hook=new Webhook(env);
    }

    boolean enabled() { return queue.enabled(); }

    private void safe(Runnable work) {
        try { work.run(); }
        catch (RuntimeException e) {
            LoggerFactory.getLogger(MonitorService.class).warn("监控任务暂不可用，将重试 ({})",e.getClass().getSimpleName());
        }
    }

    String create(Settings s) throws IOException {
        if (s.name()==null || s.name().isBlank() || s.name().length()>80 || s.mode()==null || s.policy()==null)
            throw new IllegalArgumentException("请填写计划名称（1–80 字）、模式与规则");
        if (s.intervalMinutes()<1 || s.intervalMinutes()>10080)
            throw new IllegalArgumentException("间隔应为 1–10080 分钟");
        if (s.webhook() && !hook.configured()) throw new IllegalArgumentException("服务端尚未配置 Webhook");
        if (!"JUDGE".equals(s.mode()) && s.policy().rules().stream().anyMatch(r->Regression.JUDGED.contains(r.metric())))
            throw new IllegalArgumentException("忠实度、相关性与幻觉率需要开启裁判");
        BatchRunner runner;
        if ("DEMO".equals(s.mode())) {
            if (s.datasetId()!=null || s.version()!=null || s.difficulty()!=null || s.k()!=null)
                throw new IllegalArgumentException("演示模式使用固定题集");
            runner=BatchRunner.demo(null);
        } else {
            if (!Set.of("LIVE","JUDGE").contains(s.mode()) || s.datasetId()==null || s.version()==null || s.version()<1)
                throw new IllegalArgumentException("请选择真实接口模式和已发布的题集版本");
            var snapshot=datasets.read(s.datasetId(),s.version());
            var plan=snapshot.plan(s.difficulty(),"Baseline","Candidate",s.k()==null ? 3 : s.k());
            runner=BatchRunner.live(plan,"JUDGE".equals(s.mode()),env);
        }
        return store.create(s,runner.plan(),queue.config(s.mode()),System.currentTimeMillis());
    }

    void tick() {
        for (var pending : store.completed()) safe(()->{
            try (var scope=new ProjectScope(pending.projectId())) { finish(pending); }
        });
        store.enqueueDue(System.currentTimeMillis());
    }

    private void finish(Pending pending) {
        Regression.Decision decision;
        if ("DONE".equals(pending.phase())) {
            try {
                var previous=pending.previousId()==null ? null : history.get(pending.previousId()).scores();
                decision=Regression.decide(pending.settings().policy(),history.result(pending.jobId()),previous);
            } catch (IOException | NoSuchElementException e) {
                decision=Regression.Decision.error("评测快照或参考批次不可用");
            }
        } else {
            decision=Regression.Decision.error("CANCELLED".equals(pending.phase()) ? "批次已取消" : "批次执行失败，请检查接口或裁判配置");
        }
        store.finish(pending,decision,System.currentTimeMillis());
    }

    void deliver() {
        var work=store.claim(System.currentTimeMillis());
        if (work!=null) store.delivered(work,hook.send(work.event()),System.currentTimeMillis());
    }

    public void close() { timers.shutdownNow(); }
}
