package dev.ragdiff;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.*;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class ProjectIsolationTest {
    @Test void scopesAreNestedAndDoNotLeakToPools() throws Exception {
        assertEquals(1,ProjectScope.id());
        var pool=Executors.newSingleThreadExecutor();
        try (var scope=new ProjectScope(25)) {
            assertEquals(1L,pool.submit(ProjectScope::id).get());
            try (var nested=new ProjectScope(26)) { assertEquals(26,ProjectScope.id()); }
            assertEquals(25,ProjectScope.id());
        } finally { pool.shutdownNow(); }
        assertEquals(1,ProjectScope.id());
    }

    @Test void passwordsUseUniqueSaltsAndVerify() {
        String pass=UUID.randomUUID().toString();
        var stored=Accounts.hash(pass);
        assertNotEquals(stored,Accounts.hash(pass));
        assertTrue(Accounts.matches(pass,stored));
        assertFalse(Accounts.matches("different-value",stored));
        assertThrows(Accounts.Denied.class,()->Accounts.validatePassword("short"));
    }

    @Test void invalidModesCannotSilentlyEnableLocalAccess() {
        try (var history=new HistoryStore(Map.of())) {
            assertThrows(IllegalStateException.class,()->new Accounts(history,false,Map.of("RAGDIFF_AUTH","team")));
            assertThrows(IllegalStateException.class,()->new Accounts(history,false,Map.of("RAGDIFF_AUTH","typo")));
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_DB_URL",matches=".+")
    void projectBoundariesIncludeDetailEditsVersionsAndAggregates() throws Exception {
        var url=System.getenv("RAGDIFF_TEST_DB_URL");
        assertTrue(url.contains("/ragdiff_test?"));
        long project=1000000000L+new Random().nextInt(100000000);
        try (var db=new HistoryStore(Map.of("RAGDIFF_DB_URL",url,"RAGDIFF_DB_PASSWORD",System.getenv("RAGDIFF_TEST_DB_PASSWORD")))) {
            var result=BatchRunner.demo(12).run();
            var datasets=new DatasetStore(db);
            var monitors=new MonitorStore(db);
            String experiment=result.id(),set,plan;
            try (var scope=new ProjectScope(project)) {
                db.save(result,DemoRag.plan(12));
                var d=datasets.save(Dataset.create("private"));
                d=datasets.save(d.add(new Dataset.Source("A","doc","7 days")));
                var label=new Dataset.Annotation("A","how long","test",List.of("7 days"),"7 days",
                        Dataset.Difficulty.EASY,Dataset.State.APPROVED,"");
                set=datasets.publish(datasets.save(d.edit(null,label)),"release").id();
                plan=monitors.create(new MonitorStore.Settings("internal","DEMO",null,null,null,null,60,false,
                        new Regression.Policy(List.of(new Regression.Rule("recall",0.5,null)))),DemoRag.plan(12),"DEMO",1);
                assertEquals(1,db.trend(experiment,"recall",10).size());
                assertEquals(1,datasets.versions(set).size());
            }
            try (var scope=new ProjectScope(project+1)) {
                assertTrue(datasets.list().isEmpty());
                assertTrue(datasets.versions(set).isEmpty());
                assertThrows(NoSuchElementException.class,()->datasets.read(set,1));
                assertThrows(NoSuchElementException.class,()->db.get(experiment));
                assertThrows(NoSuchElementException.class,()->db.result(experiment));
                assertThrows(NoSuchElementException.class,()->db.edit(experiment,new HistoryStore.Edit("wrong",null,true)));
                assertEquals(0,db.search("",false,"","",1,10).total());
                assertThrows(NoSuchElementException.class,()->monitors.enable(plan,true,2));
                assertThrows(NoSuchElementException.class,()->monitors.start(plan,false,2));
                assertTrue(monitors.schedules().isEmpty());
                assertTrue(UsageStore.dashboard(db,7).recent().isEmpty());
            }
            try (var scope=new ProjectScope(project)) {
                assertFalse(db.get(experiment).archived());
                assertEquals(result.name(),db.get(experiment).title());
            }
        }
    }
}
