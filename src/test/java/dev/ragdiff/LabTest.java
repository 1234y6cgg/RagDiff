package dev.ragdiff;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static dev.ragdiff.Lab.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class LabTest {
    private final Strategy a=new Strategy(Split.FIXED,64,0,Search.BM25,false,Answer.EXTRACT);
    private final Strategy b=new Strategy(Split.RECURSIVE,96,12,Search.HYBRID,true,Answer.EXTRACT);
    private final Models local=Models.load(Map.of());
    private final HistoryStore db=new HistoryStore(Map.of());
    private final DatasetStore store=new DatasetStore(db);
    private final LabController api=new LabController(store,db);
    private final LabController.Request demo=new LabController.Request("demo",1,2,a,b,null);

    @Test void demoUsesAllPairsAndRecordsStagesAndEvidence() throws Exception {
        var result=api.run(demo);
        assertEquals(7,result.paired());
        assertEquals(14,result.calls().size());
        result.experiment().validate();
        assertEquals(6,result.lab().evidence().total());
        var first=result.experiment().cases().get(0);
        assertTrue(first.baseline().retrieved().contains("KB-01"));
        assertFalse(first.baseline().contexts().get("KB-01").contains(first.references().get(0)));
        assertTrue(first.candidate().contexts().get("KB-01").contains(first.references().get(0)));
        assertTrue(result.lab().evidence().candidate()>result.lab().evidence().baseline(),result.lab().evidence().toString());
        assertEquals(1,result.report().metrics().get("abstention").candidate());
        assertTrue(result.calls().get(1).capture().last().spans().stream().anyMatch(s->s.stage()==Pipeline.Stage.RERANK));
        assertEquals(result,Input.JSON.readValue(Input.JSON.writeValueAsBytes(result),BatchRunner.Result.class));
    }

    @Test void chunksPreserveCodePointsOverlapAndDocumentIdentity() throws Exception {
        String source="备份".repeat(27)+"云🌍"+"备份".repeat(60);
        var docs=List.of(new Dataset.Source("x","test",source));
        var strategy=new Strategy(Split.FIXED,56,8,Search.TFIDF,true,Answer.EXTRACT);
        var chunks=LabChunks.split(docs,strategy,local);
        assertTrue(chunks.get(0).text().endsWith("🌍"));
        assertEquals(48,chunks.get(1).offset());
        var index=new LabIndex(docs,strategy,local);
        assertEquals(List.of("x"),index.query("备份",5).outcome().run().retrieved());
        assertTrue(index.query("no such topic",2).outcome().run().abstained());
    }

    @Test void publishedSnapshotDoesNotReadNewDraftOrReferenceAsContext() throws Exception {
        var created=store.save(Dataset.create("test"));
        var doc=store.save(created.add(new Dataset.Source("d","title","退款需要提供订单号。")));
        var draft=store.save(doc.edit(null,new Dataset.Annotation("d","退款需要什么？","示例",List.of("秘密标签"),"订单号",
                        Dataset.Difficulty.EASY,Dataset.State.APPROVED,"")));
        var version=store.publish(draft,"v1");
        store.save(version.add(new Dataset.Source("extra","extra","退款需要秘密标签。")));
        var result=api.run(new LabController.Request(draft.id(),1,5,a,b,null));
        var run=result.experiment().cases().get(0).candidate();
        assertEquals(List.of("d"),run.retrieved());
        assertEquals("退款需要提供订单号。",run.answer());
    }

    @Test void invalidRequestsRejectedBeforeIndexing() throws Exception {
        var mvc=standaloneSetup(api).build();
        var draft=new LabController.Request("demo",null,2,a,b,"hi");
        mvc.perform(post("/api/lab/run").contentType("application/json").content(Input.JSON.writeValueAsBytes(draft)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/lab/preview").contentType("application/json").content(Input.JSON.writeValueAsBytes(demo)))
                .andExpect(status().isBadRequest());
        assertThrows(IllegalArgumentException.class,()->new Strategy(Split.FIXED,80,40,Search.BM25,true,Answer.CHAT).validate(local));
        assertThrows(IllegalArgumentException.class,()->new Strategy(Split.SEMANTIC,80,0,Search.BM25,true,Answer.EXTRACT).validate(local));
    }

    @Test void modelResponsesReorderedAndInvalidCitationsExcludedFromPairs() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var citation=new AtomicReference<>("d");
        var invalid=new AtomicReference<>(false);
        server.createContext("/model",exchange->{
            var request=Input.JSON.readTree(exchange.getRequestBody());
            Object response;
            if(request.has("input")) {
                var rows=new ArrayList<Object>();
                for(var input:request.get("input"))
                    rows.add(0,Map.of("index",invalid.get()?0:rows.size(),"embedding",
                            input.asText().contains("alpha")?List.of(1,0):List.of(0,1)));
                response=Map.of("data",rows);
            } else {
                var answer=new LabModels.Answer("alpha",false,List.of(citation.get()));
                response=Map.of("choices",List.of(Map.of("message",Map.of("content",Input.JSON.writeValueAsString(answer)))));
            }
            byte[] bytes=Input.JSON.writeValueAsBytes(response);
            exchange.sendResponseHeaders(200,bytes.length);
            try(var out=exchange.getResponseBody()) { out.write(bytes); }
        });
        server.start();
        try {
            var url="http://127.0.0.1:"+server.getAddress().getPort()+"/model";
            var models=Models.load(Map.of("RAGDIFF_LAB_EMBED_URL",url,"RAGDIFF_LAB_EMBED_MODEL","vectors",
                    "RAGDIFF_LAB_CHAT_URL",url,"RAGDIFF_LAB_CHAT_MODEL","chat"));
            var docs=List.of(new Dataset.Source("x","X","beta。"),new Dataset.Source("d","D","alpha。"));
            var dense=new Strategy(Split.SEMANTIC,80,0,Search.DENSE,false,Answer.CHAT);
            var index=new LabIndex(docs,dense,models);
            assertEquals(List.of("d"),index.query("alpha",1).outcome().run().citations());
            citation.set("fake");
            var plan=new BatchPlan("case","a","b",1,null,1,30000,0,List.of(
                    new BatchPlan.Question("one","cat","alpha",List.of("d"),List.of("alpha"))));
            var result=new BatchRunner("LAB",plan,null,null,null)
                    .runLab(new LabIndex(docs,a,local),index,Lab.demo());
            assertEquals(0,result.paired());
            assertEquals(4,result.exitCode());
            assertNotNull(result.calls().get(0).unpairedRun());
            assertEquals("GENERATE_FAILED",result.calls().get(1).error());
            invalid.set(true);
            assertThrows(IOException.class,()->LabModels.embed(models.embed(),List.of("alpha","beta")));
        } finally { server.stop(0); }
    }

    @Test @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_DB_URL",matches=".+")
    void mysqlLabSnapshotIsProjectScoped() throws Exception {
        String url=System.getenv("RAGDIFF_TEST_DB_URL");
        assertTrue(url.contains("/ragdiff_test"));
        try(var mysql=new HistoryStore(Map.of("RAGDIFF_DB_URL",url,"RAGDIFF_DB_PASSWORD",System.getenv("RAGDIFF_TEST_DB_PASSWORD")))) {
            var result=new LabController(new DatasetStore(mysql),mysql).run(demo);
            assertEquals(result,mysql.result(result.id()));
            assertEquals("LAB",mysql.get(result.id()).mode());
            try(var scope=new ProjectScope(987654321L)) {
                assertThrows(NoSuchElementException.class,()->mysql.result(result.id()));
            }
        }
    }
}
