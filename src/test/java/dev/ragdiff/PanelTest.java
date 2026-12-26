package dev.ragdiff;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class PanelTest {
    @Test void demoShowsPairwiseDisagreementAndStablePrimaryGate() throws Exception {
        var report = new JudgeController().demo().report();
        var a=report.judge().analysis();
        assertEquals(3,a.models().size());
        assertEquals(3,a.comparisons().size());
        assertEquals(11,a.comparable());
        assertTrue(a.disputed()>=3);
        assertEquals(10.0/11,a.comparisons().get(0).hallucinationAgreement(),1e-12);
        assertEquals(0.5/11,a.comparisons().get(0).faithfulnessMae(),1e-12);
        for (var m:a.models()) {
            assertEquals(11,m.usage().measured());
            assertTrue(m.usage().costUsd().signum()>0);
        }
        var snapshot=Input.JSON.readValue(Input.JSON.writeValueAsBytes(report),Evaluator.Report.class);
        assertEquals(report,snapshot);
    }

    @Test void agreementExcludesMissingAndHandlesConstantLabels() throws Exception {
        var r=new JudgeController().demo().report().rows();
        var ok=r.get(0).judgment().baseline();
        var bad=r.get(0).judgment().candidate();
        var skip=r.get(5).judgment().candidate();
        var pair=Panel.compare("A","B",List.of(ok,bad,skip),List.of(bad,ok,bad));
        assertEquals(2,pair.count());
        assertEquals(-1,pair.kappa());
        assertEquals(0,pair.hallucinationAgreement());
        assertNull(Panel.compare("A","B",List.of(ok),List.of(ok)).kappa());
        assertNull(Panel.compare("A","B",List.of(ok),List.of(skip)).faithfulnessMae());
    }

    @Test void invalidPricesKeysAndDuplicateNamesAreRejected() {
        String one = "{\"model\":\"x\",\"url\":\"http://localhost/j\"}";
        for (var raw : List.of("[]","["+one+","+one+"]","[null]","[{}]",
                "["+one.replace("}",",\"inputPerMillion\":1}")+"]",
                "["+one.replace("}",",\"apiKeyEnv\":\"RAGDIFF_DB_PASSWORD\"}")+"]"))
            assertThrows(IllegalArgumentException.class,()->new JudgeConfig(Map.of("RAGDIFF_JUDGES",raw)));
        assertThrows(IllegalArgumentException.class,()->new Panel.Rate(BigDecimal.ONE,BigDecimal.ONE.negate()));
    }

    @Test void unknownUsageIsNotBilledAsFree() throws Exception {
        var sample=new JudgeController().demo().report().rows().get(0).judgment().baseline();
        var unmeasured=Panel.Tokens.read(Input.JSON.readTree("{\"prompt_tokens\":-1,\"completion_tokens\":3}"));
        assertNull(unmeasured.input());
        assertNull(Panel.usage(List.of(sample),Panel.Rate.UNKNOWN).costUsd());
        var reused=Panel.usage(List.of(sample.reused()),Panel.Rate.UNKNOWN);
        assertEquals(0,reused.calls());
        assertEquals(1,reused.reused());
        assertEquals(BigDecimal.ZERO,reused.costUsd());
    }

    @Test void malformedVerdictStillCountsReportedTokensAndIsolatesPeerFailure() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),4);
        server.createContext("/",exchange -> {
            try (exchange) {
                var request=Input.JSON.readTree(exchange.getRequestBody());
                var evidence=Input.JSON.readValue(request.at("/messages/1/content").asText(),Judge.Evidence.class);
                var claim=new Judge.Claim(evidence.answer(),Judge.Label.UNSUPPORTED,"","","no evidence");
                String content=request.path("model").asText().equals("bad") ? "invalid" :
                        Input.JSON.writeValueAsString(new Judge.Verdict(3,"ok",List.of(claim)));
                var bytes=Input.JSON.writeValueAsBytes(Map.of("usage",Map.of("prompt_tokens",200,"completion_tokens",20),
                        "choices",List.of(Map.of("message",Map.of("content",content)))));
                exchange.sendResponseHeaders(200,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            String url="http://127.0.0.1:"+server.getAddress().getPort();
            String config="""
                    [{"model":"good","url":"%s","apiKeyEnv":"RAGDIFF_MAIN_API_KEY"},
                     {"model":"bad","url":"%s","inputPerMillion":2,"outputPerMillion":3}]
                    """.formatted(url,url);
            var cfg=new JudgeConfig(Map.of("RAGDIFF_JUDGES",config,"RAGDIFF_MAIN_API_KEY","sensitive"));
            var experiment=new JudgeController().demo().experiment();
            var report=new Evaluator().evaluate(experiment,cfg.create());
            assertEquals(11,report.judge().errors());
            assertFalse(report.passed());
            var stats=report.judge().analysis();
            assertEquals(11,stats.models().get(0).usage().calls());
            assertEquals(3,stats.models().get(1).usage().measured());
            assertEquals(0,new BigDecimal("0.00138").compareTo(stats.models().get(1).usage().costUsd()));
            assertEquals(0,stats.comparable());
            assertFalse(Input.JSON.writeValueAsString(List.of(cfg.info(),report)).contains("sensitive"));
        } finally { server.stop(0); }
    }
}
