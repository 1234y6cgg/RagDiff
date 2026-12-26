package dev.ragdiff;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class HistoryTest {
    private Experiment demo() throws Exception {
        try(var in=Files.newInputStream(Path.of("examples/demo.json"))) {return Input.read(in);}
    }

    private BatchRunner.Result wrap(Experiment e) {
        var report=new Evaluator().evaluate(e);
        int n=e.cases().size();
        return new BatchRunner.Result(UUID.randomUUID().toString(),"OFFLINE",e.name(),n,n,0,0,0,0,0,
                List.of(),e,report,report.passed(),report.passed()?0:2);
    }

    @Test void fingerprintsIgnoreOrderingButDetectAnnotationDrift() throws Exception {
        var e=demo();
        var first=wrap(e);
        String key=HistoryAnalysis.suite(first,null);
        Collections.reverse(e.cases());
        assertEquals(key,HistoryAnalysis.suite(wrap(e),null));
        e.cases().stream().filter(Experiment.Sample::answerable).findFirst().orElseThrow().references().add("new");
        assertNotEquals(key,HistoryAnalysis.suite(wrap(e),null));
    }

    @Test void changingKChangesCohortAndLowerLatencyWins() throws Exception {
        var e=demo();
        var a=wrap(e);
        var b=wrap(new Experiment(e.name(),e.baseline(),e.candidate(),1,e.gate(),e.cases()));
        var suite=HistoryAnalysis.suite(a,null);
        assertNotEquals(HistoryAnalysis.scores(a,suite).get("recall").cohort(),
                HistoryAnalysis.scores(b,suite).get("recall").cohort());
        assertEquals("UP",HistoryAnalysis.direction("p95Ms",-20));
        assertEquals("DOWN",HistoryAnalysis.direction("hallucinationRate",.2));
        assertEquals("FLAT",HistoryAnalysis.direction("recall",0));
    }

    @Test void fallbackRequiresNoDatabase() {
        try(var store=new HistoryStore(Map.of())) {
            assertFalse(store.enabled());
            assertThrows(HistoryStore.Unavailable.class,()->store.get("unknown"));
        }
    }

    private HistoryStore database() {
        String url=System.getenv("RAGDIFF_TEST_DB_URL");
        assertTrue(url.contains("/ragdiff_test"));
        return new HistoryStore(Map.of("RAGDIFF_DB_URL",url,"RAGDIFF_DB_PASSWORD",System.getenv("RAGDIFF_TEST_DB_PASSWORD")));
    }

    @Test @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_DB_URL",matches=".+")
    void mysqlPersistsAcrossPoolsAndSupportsLifecycle() throws Exception {
        var result=wrap(demo());
        String id=result.id();
        try(var db=database()) {
            db.save(result,null);
            assertThrows(HistoryStore.Unavailable.class,()->db.save(result,null));
            assertEquals(1,db.search(id,false,"","",1,10).total());
        }
        try(var db=database()) {
            assertEquals(result,db.result(id));
            assertTrue(db.trend(id,"answerF1",10).stream().anyMatch(p -> p.id().equals(id)));
            var title="实验 ✅ "+id;
            db.edit(id,new HistoryStore.Edit(title,"记录 ' <script> 中文",true));
            assertEquals(0,db.search(id,false,"","",1,10).total());
            assertEquals(title,db.search(id,true,"passed","OFFLINE",1,10).items().get(0).title());
            assertEquals(0,db.search("' OR 1=1 --",true,"","",1,10).total());
            assertTrue(db.trend(id,"recall",10).stream().noneMatch(p -> p.id().equals(id)));
            db.edit(id,new HistoryStore.Edit(null,null,false));
            assertEquals(result.name(),db.result(id).name());
            assertFalse(db.get(id).archived());
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_DB_URL",matches=".+")
    void mysqlRollsBackHeaderIfMetricInsertFails() throws Exception {
        var good=wrap(demo());
        var r=good.report();
        var metrics=new HashMap<>(r.metrics());
        metrics.put("x".repeat(60),r.metrics().get("recall"));
        var badReport=new Evaluator.Report(r.name(),r.baseline(),r.candidate(),r.k(),metrics,
                r.rows(),r.checks(),r.passed(),null);
        var broken=new BatchRunner.Result(good.id(),"OFFLINE",good.name(),good.total(),good.paired(),
                0,0,0,0,0,List.of(),good.experiment(),badReport,true,0);
        try(var db=database()) {
            assertThrows(HistoryStore.Unavailable.class,()->db.save(broken,null));
            assertThrows(NoSuchElementException.class,()->db.get(broken.id()));
            db.save(good,null);
            assertEquals(good,db.result(good.id()));
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_DB_URL",matches=".+")
    void mysqlComparesByQuestionAndRejectsIncompatibleMetrics() throws Exception {
        try(var db=database()) {
            var api=new HistoryController(db);
            var ids=api.examples();
            var first=ids.get(0);
            var last=ids.get(5);
            var cmp=api.compare(first,last,"answerF1");
            assertEquals(14,cmp.rows().size());
            assertEquals(3,cmp.rows().stream().filter(r->r.direction().equals("DOWN")).count());
            assertTrue(cmp.metrics().stream().allMatch(m->m.warning()==null));
            assertEquals(6,api.trend(last,"answerF1",6).size());
            var e=demo();
            var k1=wrap(new Experiment(e.name(),e.baseline(),e.candidate(),1,e.gate(),e.cases()));
            db.save(k1,null);
            var different=api.compare(first,k1.id(),"recall");
            assertTrue(different.metrics().stream().allMatch(m->m.delta()==null));
            assertTrue(different.rows().isEmpty());
            var graded=new JudgeController().demo();
            var id=db.record("REVIEW",graded.experiment(),graded.report());
            assertEquals(graded.report(),db.result(id).report());
            assertEquals(0.7,db.get(id).scores().get("faithfulness").candidate(),1e-9);
        }
    }
}
