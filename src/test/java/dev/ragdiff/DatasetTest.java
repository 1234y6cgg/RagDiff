package dev.ragdiff;

import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.web.MockMultipartFile;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.*;

import static dev.ragdiff.Dataset.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class DatasetTest {
    private static final Source DOC=new Source("KB-1","手册","退款时限：7 个工作日。\n超过期限时需要提交的材料：订单号。");
    private static final Annotation YES=new Annotation("KB-1","多久到账？","账单",List.of("7 个工作日","七个工作日"),
            "退款时限：7 个工作日。",Difficulty.EASY,State.APPROVED,"内部审核");

    private DatasetStore memory() { return new DatasetStore(new HistoryStore(Map.of())); }

    @Test void demoGeneratesAllLevelsAndNothingIsAutoApproved() throws Exception {
        var store=memory();
        var d=new DatasetController(store).demo();
        assertEquals(12,d.items().size());
        for (var level:Difficulty.values()) assertTrue(d.items().stream().anyMatch(i->i.label().difficulty()==level));
        assertTrue(d.approved().isEmpty());
        assertThrows(IllegalArgumentException.class,()->store.publish(d,""));
        assertThrows(IllegalArgumentException.class,()->new QuestionGenerator(Map.of()).run(d,
                new QuestionGenerator.Request("KB-01","LOCAL",20,null)));
        assertTrue(d.items().stream().allMatch(i->d.sources().get(0).text().contains(i.label().quote())));
    }

    @Test void snapshotsAreFrozenAndCanBeRestoredWithConflictDetection() {
        var store=memory();
        var start=store.save(Dataset.create("回归"));
        var draft=store.save(start.add(DOC));
        assertThrows(DatasetStore.Conflict.class,()->store.save(start.settings("过期",true)));
        var first=store.publish(store.save(draft.edit(null,YES)),"第一版");
        String id=first.id();
        var q=first.items().get(0);
        var edited=first.edit(q.id(),new Annotation("KB-1","新的问题","账单",List.of(),"",Difficulty.HARD,
                State.APPROVED,"应拒答"));
        var second=store.publish(store.save(edited),"第二版");
        assertEquals(2,second.latest());
        assertEquals(YES,store.read(id,1).items().get(0).label());
        var unknown=store.read(id,2).plan(null,"a","b",3).cases().get(0);
        assertTrue(unknown.references().isEmpty() && unknown.relevant().isEmpty());
        assertEquals(Difficulty.HARD,unknown.difficulty());
        var restore=store.save(second.restore(store.read(id,1)));
        assertEquals(2,restore.latest());
        assertEquals(q,restore.items().get(0));
        assertEquals(2,store.versions(id).size());
        assertThrows(DatasetStore.Conflict.class,()->store.publish(edited,"并发发布"));
        assertThrows(IllegalArgumentException.class,()->restore.settings("归档",true).remove(q.id()));
    }

    @Test void badEvidenceDuplicateQuestionsAndDanglingReferencesAreBlocked() {
        var draft=Dataset.create("账单").add(DOC).edit(null,YES);
        assertThrows(IllegalArgumentException.class,()->draft.add(DOC));
        assertThrows(IllegalArgumentException.class,()->draft.removeSource("KB-1"));
        assertThrows(IllegalArgumentException.class,()->draft.edit(null,YES));
        assertThrows(IllegalArgumentException.class,()->draft.edit(null,new Annotation("KB-1","问题","分类",
                List.of("x"),"不存在",Difficulty.HARD,State.APPROVED,"")));
        assertThrows(IllegalArgumentException.class,()->draft.plan(Difficulty.MEDIUM,"a","b",3));
    }

    @Test void onlyApprovedItemsPassThroughSuiteAndNoReviewerNotesLeak() throws Exception {
        var store=memory();
        var demo=new DatasetController(store).demo();
        var d=store.save(demo.edit(null,new Annotation("KB-01","专业版容量？","容量",List.of("100 GB"),
                "100 GB",Difficulty.EASY,State.APPROVED,"private")));
        d=store.save(d.edit(null,new Annotation("KB-01","其他？","其他",List.of(),"",Difficulty.HARD,State.REJECTED,"")));
        var done=store.publish(d,"测试");
        var data=Input.JSON.writeValueAsBytes(store.read(done.id(),1).plan(null,"a","b",3));
        assertFalse(new String(data,StandardCharsets.UTF_8).contains("private"));
        var plan=Input.read(new ByteArrayInputStream(data),BatchPlan.class);
        plan.validate(false);
        assertEquals(1,plan.cases().size());
        assertEquals(Difficulty.EASY,plan.cases().get(0).pair(null,null).difficulty());
        assertEquals(List.of("KB-01"),plan.cases().get(0).relevant());
    }

    @Test void importsUtf8WordAndTextPdfAndRejectsUnsupportedInput() throws Exception {
        assertEquals("标题",DocumentText.extract("a.md","\uFEFF标题".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class,()->DocumentText.extract("x.txt",new byte[]{-1}));
        assertThrows(IllegalArgumentException.class,()->DocumentText.extract("x.bin",new byte[]{1}));
        var bytes=new ByteArrayOutputStream();
        try (var zip=new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<document><p><t>第一</t><t>行</t></p><p><t>第二行</t></p></document>".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals("第一行\n第二行",DocumentText.extract("a.docx",bytes.toByteArray()));
        bytes.reset();
        try (var pdf=new PDDocument()) {
            var page=new PDPage();
            pdf.addPage(page);
            try (var content=new PDPageContentStream(pdf,page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),12);
                content.newLineAtOffset(55,520);
                content.showText("Trial: 14 days");
                content.endText();
            }
            pdf.save(bytes);
        }
        assertEquals("Trial: 14 days",DocumentText.extract("manual.pdf",bytes.toByteArray()));
    }

    @Test void multipartAndApiRequireFreshRevisions() throws Exception {
        var store=memory();
        var d=store.save(Dataset.create("接口"));
        var api=standaloneSetup(new DatasetController(store)).build();
        String path="/api/datasets/"+d.id();
        api.perform(multipart(path+"/documents").file(new MockMultipartFile("file","x.txt","text/plain",
                        DOC.text().getBytes(StandardCharsets.UTF_8))).param("name","文档").param("code","KB-1")
                        .param("revision","1")).andExpect(status().isOk());
        String request="{\"sourceId\":\"KB-1\",\"mode\":\"LOCAL\",\"count\":3}";
        api.perform(post(path+"/generate?revision=1").contentType("application/json").content(request))
                .andExpect(status().isConflict());
        api.perform(post(path+"/generate?revision=2").contentType("application/json").content(request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(3));
        api.perform(get(path+"/versions/1/suite")).andExpect(status().isNotFound());
    }

    @Test void modelGenerationValidatesEvidenceBeforeWriting() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),4);
        var quote=new AtomicReference<>("7 个工作日");
        server.createContext("/",ex->{
            try(ex) {
                var item=new QuestionGenerator.Proposal("退款需等待多久？","7 个工作日",quote.get(),"退款",Difficulty.EASY);
                String json=Input.JSON.writeValueAsString(new QuestionGenerator.Output(List.of(item)));
                var bytes=Input.JSON.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",json)))));
                ex.sendResponseHeaders(200,bytes.length);
                ex.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var generator=new QuestionGenerator(Map.of("RAGDIFF_GENERATOR_URL","http://127.0.0.1:"+server.getAddress().getPort(),
                    "RAGDIFF_GENERATOR_MODEL","mock"));
            var d=Dataset.create("模型").add(DOC);
            var request=new QuestionGenerator.Request(DOC.id(),"MODEL",1,Difficulty.EASY);
            assertEquals(State.PENDING,generator.run(d,request).items().get(0).label().state());
            quote.set("30 个工作日");
            assertThrows(IllegalArgumentException.class,()->generator.run(d,request));
        } finally {server.stop(0);}
    }

    @Test @EnabledIfEnvironmentVariable(named="RAGDIFF_TEST_DB_URL",matches=".+")
    void mysqlSurvivesReopenAndRollsBackStalePublish() {
        var env=Map.of("RAGDIFF_DB_URL",System.getenv("RAGDIFF_TEST_DB_URL"),
                "RAGDIFF_DB_PASSWORD",System.getenv("RAGDIFF_TEST_DB_PASSWORD"));
        assertTrue(env.get("RAGDIFF_DB_URL").contains("/ragdiff_test?"));
        Dataset original;
        try (var db=new HistoryStore(env)) {
            var store=new DatasetStore(db);
            var d=store.save(Dataset.create("持久化"));
            d=store.save(d.add(DOC));
            original=store.save(d.edit(null,YES));
            store.publish(original,"v1");
        }
        try (var db=new HistoryStore(env)) {
            var store=new DatasetStore(db);
            assertThrows(DatasetStore.Conflict.class,()->store.publish(original,"过期"));
            assertEquals(1,store.versions(original.id()).size());
            assertEquals(YES,store.read(original.id(),1).items().get(0).label());
            assertTrue(store.list().stream().anyMatch(v->v.id().equals(original.id()) && v.latest()==1));
        }
    }
}
