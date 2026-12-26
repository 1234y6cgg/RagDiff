package dev.ragdiff;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

class BatchTest {
    private HttpServer server;
    private final ExecutorService handlers = Executors.newCachedThreadPool();
    private final AtomicInteger peak = new AtomicInteger(), inFlight = new AtomicInteger();
    private final Queue<String> ids = new ConcurrentLinkedQueue<>();
    private final Queue<String> keys = new ConcurrentLinkedQueue<>();
    private final Queue<String> problems = new ConcurrentLinkedQueue<>();
    private String url;
    private String behavior = "ok";

    @BeforeEach void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),32);
        server.setExecutor(handlers);
        server.createContext("/", exchange -> {
            peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try (exchange) {
                var request = Input.JSON.readTree(exchange.getRequestBody());
                String id = request.path("id").asText();
                String side = exchange.getRequestURI().getPath().substring(1);
                var headers = exchange.getRequestHeaders();
                if (!("Bearer "+side).equals(headers.getFirst("Authorization"))) problems.add("token");
                if (request.size()!=3 || request.path("topK").asInt()!=3 ||
                        !request.path("question").asText().equals("ask "+id)) problems.add("request");
                String key = headers.getFirst("Idempotency-Key");
                keys.add(key);
                ids.add(side+id);
                int status = 200;
                String responseId = id;
                String answer = "answer "+id;
                var contexts = Map.of("A",answer);
                if (side.equals("b")) {
                    switch (behavior) {
                        case "retry" -> { if (Collections.frequency(keys,key)==1) status=503; }
                        case "mixed" -> { if (id.equals("1")) status=500; }
                        case "wrong" -> responseId = "wrong";
                        case "slow" -> pause(800);
                        case "auth" -> status=401;
                        case "missing" -> contexts = Map.of();
                    }
                }
                if (behavior.equals("all")) status=500;
                if (behavior.equals("ok")) pause(id.equals("1")?160:35);
                var output = new RagClient.Answer(responseId,List.of("A"),answer,false,List.of("A"),contexts,999999);
                var bytes = Input.JSON.writeValueAsBytes(output);
                if (behavior.equals("malformed")) bytes = "bad".getBytes(StandardCharsets.UTF_8);
                if (behavior.equals("large")) bytes = new byte[300000];
                exchange.sendResponseHeaders(status,bytes.length);
                exchange.getResponseBody().write(bytes);
            } finally { inFlight.decrementAndGet(); }
        });
        server.start();
        url = "http://127.0.0.1:"+server.getAddress().getPort();
    }

    private static void pause(int ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @AfterEach void close() {
        server.stop(0);
        handlers.shutdownNow();
    }

    private BatchPlan plan(int concurrency,int timeout,int retries) {
        var cases = new ArrayList<BatchPlan.Question>();
        for(int n=1;n<=4;n++) cases.add(new BatchPlan.Question(""+n,"test","ask "+n,
                List.of("A"),List.of("answer "+n)));
        return new BatchPlan("suite","old","new",3,new Experiment.Gate(.9,.9,.01,null),
                concurrency,timeout,retries,cases);
    }

    private BatchRunner runner(BatchPlan plan, Judge judge) {
        return new BatchRunner("LIVE",plan,new RagClient(url+"/a","a"),new RagClient(url+"/b","b"),judge);
    }

    @Test void concurrencyIsBoundedAndResultsArePairedInSourceOrder() throws Exception {
        var result=runner(plan(3,4000,0),null).run();
        assertTrue(problems.isEmpty());
        assertTrue(peak.get()>=2 && peak.get()<=3);
        assertEquals(8,result.attempts());
        assertEquals(8,new HashSet<>(keys).size());
        assertEquals(4,result.paired());
        assertTrue(result.passed());
        for(int i=0;i<4;i++) {
            var s=result.experiment().cases().get(i);
            assertEquals(""+(i+1),s.id());
            assertEquals("answer "+s.id(),s.candidate().answer());
            assertEquals(s.baseline().answer(),s.candidate().answer());
            assertNotEquals(999999,s.candidate().latencyMs());
        }
    }

    @Test void transientFailureRetriesSameKeyOnce() throws Exception {
        behavior="retry";
        var result=runner(plan(4,3000,1),null).run();
        assertEquals(12,result.attempts());
        var attempts=result.calls().get(1).capture().attempts();
        assertEquals(2,attempts.size());
        assertEquals("HTTP_503",attempts.get(0).error());
        assertNull(attempts.get(1).error());
        assertNotEquals(attempts.get(0).spanId(),attempts.get(1).spanId());
        assertEquals(8,new HashSet<>(keys).size());
        assertTrue(result.passed());
    }

    @Test void failedPairsNeverImproveOverallGate() throws Exception {
        behavior="mixed";
        var result=runner(plan(4,3000,0),null).run();
        assertEquals(4,result.exitCode());
        assertEquals(3,result.paired());
        assertEquals(3,result.report().metrics().get("answerF1").count());
        assertFalse(result.passed());
        assertFalse(result.report().passed());
        assertEquals("HTTP_500",result.calls().get(1).error());
        var item=Diagnosis.inspect(result).items().get(0);
        assertEquals("ask 1",item.question());
        assertEquals("answer 1",item.baseline().answer());
        assertEquals(Diagnosis.Cause.SERVICE,item.findings().get(0).cause());
    }

    @Test void missingAllAnswerableCasesDoesNotCrashGate() throws Exception {
        behavior="mixed";
        var p=plan(4,3000,0);
        for(int i=1;i<4;i++) {
            var q=p.cases().get(i);
            p.cases().set(i,new BatchPlan.Question(q.id(),q.category(),q.question(),List.of(),List.of()));
        }
        var result=runner(p,null).run();
        assertFalse(result.report().metrics().containsKey("recall"));
        assertDoesNotThrow(() -> result.experiment().validate());
        assertNull(result.report().checks().get(0).actual());
        assertFalse(result.report().passed());
    }

    @ParameterizedTest
    @ValueSource(strings={"wrong","all","malformed","large","slow"})
    void handlesMissingPairs(String mode) throws Exception {
        behavior=mode;
        var result=runner(plan(4,mode.equals("slow")?250:3000,0),null).run();
        assertEquals(0,result.paired());
        assertEquals(4,result.exitCode());
        assertNull(result.report());
        assertNull(result.experiment());
        assertEquals(4,Diagnosis.inspect(result).bad());
        String expected=switch(mode) {
            case "wrong" -> "ID_MISMATCH";
            case "slow" -> "TIMEOUT";
            case "malformed" -> "INVALID_RESPONSE";
            case "large" -> "EMPTY_OR_OVERSIZED";
            default -> "HTTP_500";
        };
        assertEquals(expected,result.calls().get(1).error());
    }

    @Test void authorizationFailureStopsThatEndpoint() throws Exception {
        behavior="auth";
        var result=runner(plan(1,3000,2),null).run();
        assertEquals(5,result.attempts());
        assertEquals("ENDPOINT_STOPPED",result.calls().get(3).error());
    }

    @Test void judgesBothSidesWithBoundedConcurrency() throws Exception {
        var active=new AtomicInteger();
        var high=new AtomicInteger();
        var judge=new Judge("LIVE","stub",e->{
            high.accumulateAndGet(active.incrementAndGet(), Math::max);
            pause(55);
            active.decrementAndGet();
            return new Judge.Verdict(4,"ok",List.of(new Judge.Claim(e.answer(),Judge.Label.SUPPORTED,
                    "A",e.answer(),"ok")));
        });
        var result=runner(plan(6,3000,0),judge).run();
        assertTrue(result.passed());
        assertEquals(4,result.report().judge().paired());
        assertEquals(1,result.report().metrics().get("faithfulness").candidate());
        assertTrue(high.get()>1 && high.get()<=4);
    }

    @Test void judgeFailureIsSeparateFromRequestFailure() throws Exception {
        var judge=new Judge("LIVE","stub",e->{throw new java.io.IOException("secret");});
        var result=runner(plan(4,3000,0),judge).run();
        assertEquals(3,result.exitCode());
        assertFalse(result.passed());
        assertFalse(Input.JSON.writeValueAsString(result).contains("secret"));
    }

    @Test void missingContextsBeforeJudgeAreLogged() throws Exception {
        behavior="missing";
        var result=runner(plan(2,3000,0),new Judge("LIVE","stub",e->fail())).run();
        assertEquals("MISSING_CONTEXTS",result.calls().get(1).error());
        assertEquals(4,result.exitCode());
    }

    @Test void invalidPlansNeverReachNetwork() {
        assertThrows(IllegalArgumentException.class,()->runner(plan(17,3000,0),null));
        assertThrows(IllegalArgumentException.class,()->runner(plan(4,20,0),null));
        assertThrows(IllegalArgumentException.class,()->runner(plan(4,500,3),null));
        var p=plan(4,3000,0);
        p.cases().add(p.cases().get(0));
        assertThrows(IllegalArgumentException.class,()->runner(p,null));
        assertThrows(IllegalArgumentException.class,()->new RagClient("http://example.org",""));
        assertThrows(IllegalArgumentException.class,()->new RagClient("https://user:token@example.org",""));
        var raw=new ByteArrayInputStream("{\"target\":\"oops\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class,()->Input.read(raw,BatchPlan.class));
        assertTrue(ids.isEmpty());
    }

    @Test void webJobCanBeCancelledAndConcurrentStartIsRejected() throws Exception {
        var api=new BatchController();
        try {
            var started=api.demo(1,null);
            var id=((BatchRunner.Progress)started.getBody()).id();
            assertEquals(409,api.demo(1,null).getStatusCode().value());
            assertEquals(404,api.status("other").getStatusCode().value());
            api.cancel(id);
            String phase="";
            for(int i=0;i<100 && !"CANCELLED".equals(phase);i++) {
                Thread.sleep(25);
                phase=((BatchRunner.Progress)api.status(id).getBody()).phase();
            }
            assertEquals("CANCELLED",phase);
            assertEquals(409,api.result(id).getStatusCode().value());
        } finally {api.shutdown();}
    }
}
