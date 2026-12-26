package dev.ragdiff;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static dev.ragdiff.Regression.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class MonitorTest {
    private static final Policy POLICY=new Policy(List.of(new Rule("recall",0.8,0.02)));

    private BatchRunner.Result fixture() throws IOException {
        var run=new Experiment.Run(List.of("A"),"test",false,List.of("A"),100);
        var sample=new Experiment.Sample("q","test","test?",List.of("A"),List.of("test"),run,
                new Experiment.Run(List.of("A"),"test",false,List.of("A"),120));
        var e=new Experiment("test","a","b",1,null,List.of(sample));
        var trace=new BatchRunner.Trace("q","baseline",1,100,null);
        var b=new BatchRunner.Trace("q","candidate",1,120,null);
        return new BatchRunner.Result("id","LIVE","test",1,1,1,1000,0,2,220,List.of(trace,b),
                e,new Evaluator().evaluate(e),true,0);
    }

    @Test void bundledPolicyCanBeDownloadedAndParsed() throws Exception {
        try (var resource=getClass().getResourceAsStream("/static/examples/regression-policy.json")) {
            assertNotNull(resource);
            var policy=Input.read(resource,Policy.class);
            assertEquals("PASS",decide(policy,fixture(),null).status());
        }
    }

    @Test void latencyUsesUpperBoundAndToleratesExactBoundary() throws Exception {
        var r=fixture();
        assertEquals("PASS",decide(new Policy(List.of(new Rule("p95Ms",120d,20d))),r,scores(r)).status());
        var checks=decide(new Policy(List.of(new Rule("p95Ms",119d,19d))),r,null).checks();
        assertEquals(2,checks.size());
        assertTrue(checks.stream().noneMatch(Check::passed));
    }

    @Test void missingMetricAndIncomparableHistoryBlock() throws Exception {
        var r=fixture();
        assertEquals("BLOCK",decide(new Policy(List.of(new Rule("faithfulness",0.9,null))),r,null).status());
        assertEquals("BLOCK",decide(POLICY,r,Map.of("recall",new HistoryAnalysis.Score(1,1,1,"other"))).status());
        assertEquals("ERROR",decide(POLICY,null,null).status());
    }

    @Test void rejectsInvalidPoliciesAndInsecureDestinations() {
        assertThrows(IllegalArgumentException.class,()->new Policy(List.of()));
        assertThrows(IllegalArgumentException.class,()->new Policy(List.of(new Rule("new",1d,null))));
        assertThrows(IllegalArgumentException.class,()->new Policy(List.of(new Rule("recall",null,-0.1))));
        assertThrows(IllegalArgumentException.class,()->new Policy(List.of(new Rule("recall",Double.NaN,null))));
        assertThrows(IllegalArgumentException.class,()->new Policy(List.of(new Rule("recall",null,null))));
        assertThrows(IllegalArgumentException.class,()->new Policy(List.of(POLICY.rules().get(0),POLICY.rules().get(0))));
        for (String url : List.of("http://example.org","file:///a","https://user:pass@example.org"))
            assertThrows(IllegalArgumentException.class,()->new Webhook(Map.of("RAGDIFF_WEBHOOK_URL",url)));
    }

    @Test void ciExitCodesAndArtifacts(@TempDir Path dir) throws Exception {
        Path policy=dir.resolve("policy.json"),batch=dir.resolve("batch.json"),out=dir.resolve("out.json");
        Input.JSON.writeValue(batch.toFile(),fixture());
        Input.JSON.writeValue(policy.toFile(),POLICY);
        var stream=new PrintStream(OutputStream.nullOutputStream());
        String[] args={"gate",policy.toString(),batch.toString(),batch.toString(),out.toString()};
        assertEquals(0,RagDiff.cli(args,stream,stream));
        assertEquals(1,RagDiff.cli(args,stream,stream));
        assertEquals("PASS",Input.JSON.readValue(out.toFile(),Decision.class).status());
        args[4]=dir.resolve("block.json").toString();
        Input.JSON.writeValue(policy.toFile(),new Policy(List.of(new Rule("p95Ms",119d,null))));
        assertEquals(2,RagDiff.cli(args,stream,stream));
        assertEquals("BLOCK",Input.JSON.readValue(new File(args[4]),Decision.class).status());
    }

    @Test void queueOptionalPreviewAndGuardedMutations() throws Exception {
        try (var history=new HistoryStore(Map.of());var queue=new BatchQueue(history,Map.of(),"unused");
             var service=new MonitorService(history,queue,new DatasetStore(history),Map.of())) {
            var mvc=standaloneSetup(new MonitorController(service)).build();
            mvc.perform(get("/api/monitors")).andExpect(jsonPath("$.enabled").value(false));
            mvc.perform(post("/api/monitors").contentType("application/json").content("{}")).andExpect(status().isConflict());
            mvc.perform(post("/api/monitors/preview").contentType("application/json").content(Input.JSON.writeValueAsBytes(POLICY)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PASS"));
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_REDIS_PORT",matches=".+")
    void scheduledSnapshotRegressionRetryAndRecovery() throws Exception {
        String dbUrl=System.getenv("RAGDIFF_TEST_DB_URL");
        assertTrue(dbUrl.contains("/ragdiff_test?"));
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);
        var bad=new AtomicBoolean();
        var events=new ConcurrentLinkedQueue<String>();
        var signatures=new ConcurrentLinkedQueue<String>();
        server.createContext("/hook",ex->{
            try (ex) {
                signatures.add(ex.getRequestHeaders().getFirst("X-RagDiff-Signature"));
                events.add(new String(ex.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                ex.sendResponseHeaders(events.size()==1 ? 503 : 204,-1);
            }
        });
        server.createContext("/",ex->{
            try (ex) {
                var q=Input.read(ex.getRequestBody(),RagClient.Query.class);
                // The paired baseline is always weak. Only the previous passing candidate catches this drop.
                String doc=bad.get() || ex.getRequestURI().getPath().equals("/a") ? "B" : "A";
                var answer=new RagClient.Answer(q.id(),List.of(doc),"7 days",false,List.of(doc),null,1);
                var bytes=Input.JSON.writeValueAsBytes(answer);
                ex.sendResponseHeaders(200,bytes.length);
                ex.getResponseBody().write(bytes);
            }
        });
        server.start();
        String base="http://127.0.0.1:"+server.getAddress().getPort();
        var env=Map.of("RAGDIFF_DB_URL",dbUrl,"RAGDIFF_DB_PASSWORD",System.getenv("RAGDIFF_TEST_DB_PASSWORD"),
                "RAGDIFF_REDIS_HOST","127.0.0.1","RAGDIFF_REDIS_PORT",System.getenv("RAGDIFF_TEST_REDIS_PORT"),
                "RAGDIFF_REDIS_PASSWORD",System.getenv().getOrDefault("RAGDIFF_TEST_REDIS_PASSWORD",""),
                "RAGDIFF_BASELINE_URL",base+"/a","RAGDIFF_CANDIDATE_URL",base+"/b",
                "RAGDIFF_WEBHOOK_URL",base+"/hook","RAGDIFF_WEBHOOK_SECRET","test-only");
        try (var db=new HistoryStore(env);var queue=new BatchQueue(db,env,"ragdiff:test:"+UUID.randomUUID());
             var service=new MonitorService(db,queue,new DatasetStore(db),env)) {
            var datasets=new DatasetStore(db);
            var d=datasets.save(Dataset.create("监控测试"));
            d=datasets.save(d.add(new Dataset.Source("A","policy","Refund takes 7 days")));
            var label=new Dataset.Annotation("A","Refund time?","test",List.of("7 days"),"7 days",
                    Dataset.Difficulty.HARD,Dataset.State.APPROVED,"");
            var published=datasets.publish(datasets.save(d.edit(null,label)),"test");
            var spec=new MonitorStore.Settings("定时测试","LIVE",published.id(),1,Dataset.Difficulty.HARD,1,1,true,
                    new Policy(List.of(new Rule("recall",null,0.01))));
            var id=service.create(spec);
            var store=new MonitorStore(db);
            assertNull(store.start(id,true,System.currentTimeMillis()+70000));
            store.enable(id,true,System.currentTimeMillis()-61000);
            try {
                assertTrue(store.due(System.currentTimeMillis()).contains(id));
                service.tick();
                assertNull(store.start(id,true,System.currentTimeMillis()));
                assertThrows(JobStore.Conflict.class,()->store.start(id,false,System.currentTimeMillis()));
            } finally { store.enable(id,false,System.currentTimeMillis()); }
            var first=await(service,id);
            assertTrue(first.automatic());
            assertEquals("PASS",first.decision().status());
            bad.set(true);
            String job=store.start(id,false,System.currentTimeMillis());
            var blocked=await(service,id);
            assertEquals(first.jobId(),blocked.previousId());
            assertEquals("BLOCK",blocked.decision().status());
            assertEquals("PREVIOUS",blocked.decision().checks().stream().filter(c->!c.passed()).findFirst().orElseThrow().source());
            service.deliver();
            assertEquals(1,events.size());
            try (var c=db.connect()) {
                HistoryStore.execute(c,"UPDATE rd_monitor_run SET retry_ms=0 WHERE job_id=?",job);
            }
            service.deliver();
            assertEquals(2,events.size());
            assertEquals(1,new HashSet<>(events).size());
            assertFalse(events.element().contains("Refund"));
            var mac=javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec("test-only".getBytes(),"HmacSHA256"));
            assertEquals("sha256="+HexFormat.of().formatHex(mac.doFinal(events.element().getBytes(java.nio.charset.StandardCharsets.UTF_8))),signatures.element());
            bad.set(false);
            store.start(id,false,System.currentTimeMillis());
            var recovered=await(service,id);
            assertEquals(first.jobId(),recovered.previousId());
            assertEquals("RECOVERED",recovered.eventType());
            service.deliver();
            assertEquals(3,events.size());
            assertEquals("SENT",await(service,id).delivery());
        } finally { server.stop(0); }
    }

    private MonitorStore.Run await(MonitorService service,String id) throws Exception {
        for (int i=0;i<150;i++) {
            service.tick();
            var run=service.store.recent().stream().filter(r->id.equals(r.monitorId())).findFirst().orElseThrow();
            if (run.decision()!=null) return run;
            Thread.sleep(100);
        }
        return fail("timeout");
    }
}
