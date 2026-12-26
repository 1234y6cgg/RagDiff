package dev.ragdiff;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static dev.ragdiff.Diagnosis.Cause;

class InsightTest {
    static BatchRunner.Result result;
    static Diagnosis.Report report;

    @BeforeAll static void load() throws Exception {
        result=BatchRunner.demo(12).run();
        report=Diagnosis.inspect(result);
    }

    @Test void traceIsDistinctForBothSidesAndRetainsStageDocuments() {
        assertEquals(18,report.traced());
        assertEquals(36,result.calls().stream().map(t->t.capture().traceId()).distinct().count());
        var item=report.items().get(1);
        assertEquals(Cause.RERANK,item.findings().get(0).cause());
        assertEquals(6,item.candidate().call().capture().last().spans().size());
        assertTrue(item.findings().get(0).evidence().contains("KB-03"));
        assertTrue(report.items().get(17).findings().stream().anyMatch(f->f.cause()==Cause.REFUSAL));
    }

    @Test void eachFlaggedQuestionHasExactlyOneClusterRegardlessOfInputOrder() {
        var ids=report.clusters().stream().flatMap(c->c.members().stream()).toList();
        assertEquals(report.bad(),ids.size());
        assertEquals(ids.size(),new HashSet<>(ids).size());
        assertEquals(List.of("Q02","Q09"),report.clusters().get(0).members());
        var reversed=new ArrayList<>(report.items());
        Collections.reverse(reversed);
        assertEquals(report.clusters(),BadCases.cluster(reversed));
    }

    @Test void legacyCallsNeverInventRetrievalOrRerankEvidence() throws Exception {
        var data=Input.JSON.valueToTree(result);
        data.get("calls").forEach(c->((com.fasterxml.jackson.databind.node.ObjectNode)c).remove("capture"));
        var legacy=Diagnosis.inspect(Input.JSON.treeToValue(data,BatchRunner.Result.class));
        assertEquals(0,legacy.traced());
        assertEquals(Cause.TOP_K,legacy.items().get(1).findings().get(0).cause());
        assertTrue(legacy.clusters().stream().noneMatch(c->c.cause()==Cause.RERANK));
    }

    @Test void distinguishesMissingRetrievalAndContextFromRankingLoss() throws Exception {
        var tree=Input.JSON.valueToTree(result);
        var spans=tree.at("/calls/3/capture/attempts/0/spans");
        ((com.fasterxml.jackson.databind.node.ArrayNode)spans.get(2).get("documents")).remove(3);
        ((com.fasterxml.jackson.databind.node.ArrayNode)spans.get(4).get("documents")).remove(0);
        var changed=Diagnosis.inspect(Input.JSON.treeToValue(tree,BatchRunner.Result.class));
        var causes=changed.items().get(1).findings().stream().map(Diagnosis.Finding::cause).toList();
        assertTrue(causes.contains(Cause.RETRIEVAL));
        assertTrue(causes.contains(Cause.CONTEXT));
        assertFalse(causes.contains(Cause.RERANK));
    }

    @Test void corruptAndUnrelatedRemoteSpansAreRejected() {
        var p=new Pipeline();
        var span=new Pipeline.Span("a","a",Pipeline.Stage.CONTEXT,0,10,Pipeline.Status.OK,List.of("A"));
        var good=new Pipeline.Span("b",null,Pipeline.Stage.RETRIEVE,0,10,Pipeline.Status.OK,null);
        for (var remote:List.of(new Pipeline.Remote(p.snapshot().traceId(),List.of(span)),
                new Pipeline.Remote("other",List.of(good)),new Pipeline.Remote(p.snapshot().traceId(),List.of(good,good)))) {
            p.add(Pipeline.span(),0,11,null,Input.JSON.valueToTree(remote));
            assertEquals("INVALID_TRACE",p.snapshot().last().warning());
            assertTrue(p.snapshot().last().spans().isEmpty());
        }
    }

    @Test void modelReceivesOnlyAggregateInputsAndCannotInventClusters() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),4);
        var sent=new AtomicReference<String>();
        var cluster=new AtomicReference<>("C1");
        server.createContext("/",e->{
            try(e) {
                var body=Input.JSON.readTree(e.getRequestBody());
                sent.set(body.at("/messages/1/content").asText());
                var draft=new QualityReport.Narrative("重排需要复核",List.of(new QualityReport.Action(cluster.get(),"调整截断","比较召回")));
                var reply=Map.of("usage",Map.of("prompt_tokens",245,"completion_tokens",45),
                        "choices",List.of(Map.of("message",Map.of("content",Input.JSON.writeValueAsString(draft)))));
                byte[] bytes=Input.JSON.writeValueAsBytes(reply);
                e.sendResponseHeaders(200,bytes.length);
                e.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var model=new QualityReport(Map.of("RAGDIFF_ANALYST_URL","http://127.0.0.1:"+server.getAddress().getPort(),
                    "RAGDIFF_ANALYST_MODEL","test","RAGDIFF_ANALYST_API_KEY","test-only"));
            var output=model.generate(report);
            assertEquals(245,output.tokens().input());
            assertEquals("C1",output.narrative().actions().get(0).clusterId());
            var payload=Input.JSON.readTree(sent.get());
            assertEquals(6,payload.size());
            assertEquals(3,payload.at("/clusters/0").size());
            for (var term:List.of("test-only","Q02","KB-","更换手机号",result.id(),"traceId","references"))
                assertFalse(sent.get().contains(term));
            cluster.set("C999");
            assertThrows(IllegalArgumentException.class,()->model.generate(report));
        } finally { server.stop(0); }
    }

    @Test void offlineCliPreservesRawBatchAndRejectsOverwrite(@TempDir Path dir) throws Exception {
        var batch=dir.resolve("batch.json");
        var out=dir.resolve("analysis.json");
        Input.JSON.writeValue(batch.toFile(),result);
        String[] args={"insights",batch.toString(),out.toString()};
        assertEquals(0,RagDiff.cli(args,System.out,System.err));
        assertEquals(report.bad(),Input.JSON.readTree(out.toFile()).at("/report/bad").asInt());
        assertEquals(1,RagDiff.cli(args,System.out,System.err));
    }

    @Test @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_DB_URL",matches=".+")
    void snapshotsAndLatestReportSurviveNewConnections() throws Exception {
        String url=System.getenv("RAGDIFF_TEST_DB_URL");
        assertTrue(url.contains("/ragdiff_test?"));
        var env=Map.of("RAGDIFF_DB_URL",url,"RAGDIFF_DB_PASSWORD",System.getenv("RAGDIFF_TEST_DB_PASSWORD"));
        var output=new QualityReport.Output("test",1,Panel.Tokens.UNKNOWN,new QualityReport.Narrative("复核",List.of()));
        try (var db=new HistoryStore(env)) {
            db.save(result,DemoRag.plan(12));
            assertNull(db.insight(result.id()));
            db.saveInsight(result.id(),output);
            db.saveInsight(result.id(),output);
        }
        try (var db=new HistoryStore(env)) {
            assertEquals(output,db.insight(result.id()));
            assertEquals(report,Diagnosis.inspect(db.result(result.id())));
        }
    }
}
