package dev.ragdiff;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class QueueTest {
    private HistoryStore database() {
        String url = System.getenv("RAGDIFF_TEST_DB_URL");
        assertTrue(url.contains("/ragdiff_test?"));
        return new HistoryStore(Map.of("RAGDIFF_DB_URL",url,
                "RAGDIFF_DB_PASSWORD",System.getenv("RAGDIFF_TEST_DB_PASSWORD")));
    }

    @Test void queueIsOptionalButRequiresPersistence() {
        try (var history = new HistoryStore(Map.of());
             var queue = new BatchQueue(history,Map.of(),"unused")) {
            assertFalse(queue.enabled());
            assertThrows(IllegalArgumentException.class,
                    () -> new BatchQueue(history,Map.of("RAGDIFF_REDIS_HOST","localhost"),"unused"));
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_DB_URL",matches=".+")
    void leaseFencesStaleWorkersAndCancellationWinsOverSave() throws Exception {
        try (var db = database()) {
            var jobs = new JobStore(db);
            var runner = BatchRunner.demo(8);
            String id = jobs.submit(runner,null,"DEMO",null).id();
            assertTrue(jobs.claim(id,"old"));
            assertFalse(jobs.claim(id,"other"));
            var steps = jobs.steps(id,"old");
            var failed = new RagClient.Outcome(null,"TIMEOUT",1,200);
            steps.call(0,() -> failed);
            try (var c = db.connect()) {
                HistoryStore.execute(c,"UPDATE rd_job SET lease_until=NOW(3) WHERE id=?",id);
            }
            assertTrue(jobs.ready().stream().anyMatch(t -> t.id().equals(id)));
            assertTrue(jobs.claim(id,"new"));
            assertFalse(jobs.heartbeat(id,"old"));
            assertThrows(JobStore.Conflict.class,() -> steps.call(1,() -> failed));
            assertEquals(failed,jobs.steps(id,"new").call(0,() -> fail("replayed")));
            var member = new Judge("LIVE","cancelled",e -> fail(),new Panel.Rate(java.math.BigDecimal.ONE,
                    java.math.BigDecimal.TEN),List.of());
            var charged = new Judge.Result("ERROR",null,"bad",null,null,null,new Panel.Tokens(50L,10L,false),null);
            jobs.steps(id,"new").review(0,member,() -> charged);
            jobs.cancel(id);
            var cost = UsageStore.dashboard(db,7).recent().stream().filter(r->id.equals(r.id())).findFirst().orElseThrow();
            assertEquals("CANCELLED",cost.phase());
            assertEquals(1,cost.calls());
            assertEquals(0,new java.math.BigDecimal("0.00015").compareTo(cost.costUsd()));
            assertThrows(JobStore.Conflict.class,() -> db.save(runner.run(),runner.plan(),"new"));
            assertThrows(NoSuchElementException.class,() -> db.result(id));
            assertEquals("CANCELLED",jobs.status(id).phase());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={1,2})
    @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_REDIS_PORT",matches=".+")
    void redisDispatchRestoresMissingPairWithoutMixingJudgments(int models) throws Exception {
        var calls = new ConcurrentLinkedQueue<String>();
        var reviews = new ConcurrentLinkedQueue<String>();
        AtomicBoolean first = new AtomicBoolean(true), firstJudge = new AtomicBoolean(true);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);
        server.createContext("/", exchange -> {
            try (exchange) {
                String side = exchange.getRequestURI().getPath();
                Object result;
                if (side.equals("/judge")) {
                    var body = Input.JSON.readTree(exchange.getRequestBody());
                    var evidence = Input.JSON.readValue(body.at("/messages/1/content").asText(),Judge.Evidence.class);
                    String answer = evidence.answer();
                    reviews.add(answer);
                    if (firstJudge.getAndSet(false)) { exchange.sendResponseHeaders(500,-1); return; }
                    var claim = new Judge.Claim(answer,Judge.Label.SUPPORTED,"A",answer,"ok");
                    var verdict = new Judge.Verdict(4,"ok",List.of(claim));
                    result = Map.of("usage",Map.of("prompt_tokens",100,"completion_tokens",30),
                            "choices",List.of(Map.of("message",Map.of("content",Input.JSON.writeValueAsString(verdict)))));
                } else {
                    String id = Input.read(exchange.getRequestBody(),RagClient.Query.class).id();
                    String answer = side + id;
                    calls.add(answer);
                    if (answer.equals("/b1") && first.getAndSet(false)) { exchange.sendResponseHeaders(500,-1); return; }
                    result = new RagClient.Answer(id,List.of("A"),answer,false,List.of("A"),Map.of("A",answer),1);
                }
                byte[] bytes = Input.JSON.writeValueAsBytes(result);
                exchange.sendResponseHeaders(200,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        String url = "http://127.0.0.1:"+server.getAddress().getPort();
        var env = new HashMap<>(Map.of("RAGDIFF_REDIS_HOST","127.0.0.1","RAGDIFF_REDIS_PORT",System.getenv("RAGDIFF_TEST_REDIS_PORT"),
                "RAGDIFF_REDIS_PASSWORD",System.getenv().getOrDefault("RAGDIFF_TEST_REDIS_PASSWORD",""),
                "RAGDIFF_BASELINE_URL",url+"/a","RAGDIFF_CANDIDATE_URL",url+"/b",
                "RAGDIFF_JUDGE_URL",url+"/judge","RAGDIFF_JUDGE_MODEL","test"));
        if (models==2) env.put("RAGDIFF_JUDGES","""
                [{"model":"first","url":"%s/judge","inputPerMillion":1,"outputPerMillion":2},
                 {"model":"second","url":"%s/judge","inputPerMillion":1,"outputPerMillion":2}]
                """.formatted(url,url));
        try (var db = database(); var queue = new BatchQueue(db,env,"ragdiff:test:"+UUID.randomUUID())) {
            var plan = new BatchPlan("queue","a","b",1,null,1,4000,0,List.of(
                    new BatchPlan.Question("1","test","first",List.of("A"),List.of("/a1")),
                    new BatchPlan.Question("2","test","second",List.of("A"),List.of("/a2"))));
            String key = UUID.randomUUID().toString();
            String id = queue.submit(BatchRunner.live(plan,true,env),key).id();
            assertEquals(id,queue.submit(BatchRunner.live(plan,true,env),key).id());
            assertThrows(JobStore.Conflict.class,() -> queue.submit(BatchRunner.demo(1),key));
            var original = await(queue,id);
            assertEquals(1,original.failures());
            assertEquals(1,original.judgeFailures());
            assertEquals(4,original.code());
            assertEquals(4,calls.size());
            assertEquals(2*models,reviews.size());
            String child = queue.retry(id).id();
            assertEquals(child,queue.retry(id).id());
            var fixed = await(queue,child);
            assertEquals(3+2*models-1,fixed.reused());
            assertEquals(1,fixed.attempts());
            assertEquals(0,fixed.judgeFailures());
            var restored=db.result(child);
            assertEquals(2,restored.report().judge().paired());
            assertEquals(db.result(id).calls().get(0).capture(),restored.calls().get(0).capture());
            var diagnostic=Diagnosis.inspect(restored);
            for (var item:diagnostic.items()) {
                for (var side:List.of(item.baseline(),item.candidate())) {
                    assertEquals(models,side.reviews().size());
                    for (var review:side.reviews()) {
                        assertEquals(side.call().capture().traceId(),review.timing().traceId());
                        assertTrue(review.timing().durationMs()>=0);
                    }
                }
            }
            assertEquals(1,db.result(id).paired());
            assertEquals(List.of("/a1","/b1","/a2","/b2","/b1"),List.copyOf(calls));
            assertEquals(4*models,fixed.judgeTotal());
            assertEquals(4*models+1,reviews.size());
            if (models==1) assertEquals(List.of("/a2","/b2","/a1","/b1","/a2"),List.copyOf(reviews));
            else {
                var analysis = db.result(child).report().judge().analysis();
                assertEquals(4,analysis.comparisons().get(0).count());
                assertEquals(3,analysis.models().get(0).usage().calls());
                assertEquals(2,analysis.models().get(1).usage().calls());
                assertEquals(2,analysis.models().get(1).usage().reused());
                var dashboard = UsageStore.dashboard(db,7);
                var item = dashboard.recent().stream().filter(r -> child.equals(r.id())).findFirst().orElseThrow();
                assertEquals(5,item.priced());
                assertEquals(500,item.inputTokens());
                assertEquals(150,item.outputTokens());
                assertEquals(0,new java.math.BigDecimal("0.0008").compareTo(item.costUsd()));
            }
            assertThrows(JobStore.Conflict.class,() -> queue.retry(child));
            assertTrue(queue.jobs.list(null).stream().anyMatch(j -> child.equals(j.id())));
        } finally { server.stop(0); }
    }

    private JobStore.Status await(BatchQueue queue, String id) throws Exception {
        for (int i=0;i<150;i++) {
            var status = queue.jobs.status(id);
            if ("DONE".equals(status.phase())) return status;
            assertNotEquals("FAILED",status.phase());
            Thread.sleep(100);
        }
        return fail("job timeout "+queue.jobs.status(id));
    }
}
