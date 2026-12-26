package dev.ragdiff;

import com.sun.net.httpserver.HttpServer;
import dev.ragdiff.Judge.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpTimeoutException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class JudgeTest {
    private final Evidence evidence = new Evidence("容量？", "100 GB", Map.of("A", "容量是 100 GB。"));
    private final Claim supported = new Claim("100 GB", Label.SUPPORTED, "A", "容量是 100 GB", "对应");
    private final Verdict valid = new Verdict(4, "切题", List.of(supported));

    @Test void curatedDemoSeparatesRelevanceFromFaithfulnessAndKeepsDenominators() throws Exception {
        var report = new JudgeController().demo().report();
        assertEquals("DEMO", report.judge().mode());
        assertEquals(5, report.judge().paired());
        assertEquals(6, report.judge().baseline().scored());
        assertEquals(5, report.judge().candidate().scored());
        assertEquals(1, report.judge().candidate().abstained());
        assertEquals(0, report.judge().errors());
        assertEquals(.7, report.judge().candidate().faithfulness(), 1e-9);
        assertEquals(.8, report.judge().candidate().relevance(), 1e-9);
        assertEquals(.4, report.judge().candidate().hallucinationRate(), 1e-9);
        assertEquals(5, report.metrics().get("faithfulness").count());
        assertEquals(1, report.rows().get(0).candidate().get("relevance"));
        assertEquals(0, report.rows().get(0).candidate().get("faithfulness"));
        assertEquals(.5, report.rows().get(1).candidate().get("faithfulness"));
        assertEquals(1, report.rows().get(1).candidate().get("hallucinationRate"));
        assertTrue(report.rows().get(2).candidateSignals().contains("LOW_RELEVANCE"));
        assertFalse(report.rows().get(5).baseline().containsKey("faithfulness"));
        assertFalse(report.passed());
        assertTrue(report.checks().stream().filter(c -> c.rule().equals("minRelevance")).findFirst().orElseThrow().passed());
    }

    @Test void demoApiAlwaysLabelsMockResults() throws Exception {
        standaloneSetup(new JudgeController()).build().perform(get("/api/judge/demo"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.report.judge.mode").value("DEMO"))
                .andExpect(jsonPath("$.report.rows[0].judgment.candidate.verdict.claims[0].label").value("CONTRADICTED"));
    }

    @Test void offlineEvaluationCannotSilentlyPassJudgeThresholds() throws IOException {
        var input = new JudgeController().demo().experiment();
        var report = new Evaluator().evaluate(input);
        assertNull(report.judge());
        assertFalse(report.passed());
        assertTrue(report.checks().stream().allMatch(c -> c.actual() == null && !c.passed()));
    }

    @Test void invalidEvidenceAnywherePreventsAllRequests() throws IOException {
        var input = new JudgeController().demo().experiment();
        var last = input.cases().get(5);
        var missing = new Experiment.Run(List.of("A"), "a", false, List.of(), 1);
        input.cases().set(5, new Experiment.Sample("last","x","?",List.of(),List.of(),missing,last.candidate()));
        var judge = new Judge("LIVE","test",e -> fail("must not call model"));
        assertThrows(IllegalArgumentException.class, () -> new Evaluator().evaluate(input,judge));
    }

    @Test void unknownDocumentIdsAreRejected() throws IOException {
        var input = new JudgeController().demo().experiment();
        input.cases().get(1).candidate().contexts().put("unknown","伪造");
        assertThrows(IllegalArgumentException.class, input::validate);
    }

    @Test void rejectsFabricatedOrMissingEvidenceAndInvalidRanges() {
        for (Claim bad : List.of(
                new Claim("100 GB", Label.SUPPORTED, "A", "100 MB", "错引"),
                new Claim("100 GB", Label.CONTRADICTED, "X", "100 GB", "伪造 ID"),
                new Claim("100 MB", Label.SUPPORTED, "A", "100 GB", "伪造回答"),
                new Claim("100 GB", Label.UNSUPPORTED, "A", "100 GB", "不应引用"))) {
            assertThrows(IllegalArgumentException.class, () -> Judge.validate(new Verdict(3,"ok",List.of(bad)),evidence));
        }
        assertThrows(IllegalArgumentException.class, () -> Judge.validate(new Verdict(5,"ok",List.of(supported)),evidence));
        assertThrows(IllegalArgumentException.class, () -> Judge.validate(new Verdict(3,"ok",List.of()),evidence));
        assertThrows(IllegalArgumentException.class, () -> Judge.validate(new Verdict(4,"ok",List.of(supported,supported)),evidence));
    }

    @Test void timeoutsAreNotScoresAndStopAfterThreeFailures() throws Exception {
        var calls = new AtomicInteger();
        var judge = new Judge("LIVE","test",e -> { calls.incrementAndGet(); throw new HttpTimeoutException("secret"); });
        var report = new Evaluator().evaluate(new JudgeController().demo().experiment(),judge);
        assertEquals(3,calls.get());
        assertEquals(11,report.judge().errors());
        assertNull(report.judge().candidate().faithfulness());
        assertFalse(report.metrics().containsKey("faithfulness"));
        assertFalse(report.passed());
        assertFalse(Input.JSON.writeValueAsString(report).contains("secret"));
    }

    @ParameterizedTest
    @ValueSource(strings={"http://example.com/model","https://key@example.com/api","https://example.org/?token=secret","file:///tmp/test","bad"})
    void rejectsUnsuitableConfig(String url) {
        assertThrows(IllegalArgumentException.class, () -> new ChatJudge(Map.of("RAGDIFF_JUDGE_URL",url,"RAGDIFF_JUDGE_MODEL","mock")));
    }

    @Test void localHttpAdapterChecksPayloadAuthenticationAndReturnedJson() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var authorization = new AtomicReference<String>();
        var body = new AtomicReference<String>();
        var code = new AtomicInteger(200);
        var result = new AtomicReference<>(Input.JSON.writeValueAsString(valid));
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                body.set(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                byte[] output = Input.JSON.writeValueAsBytes(Map.of("choices",List.of(Map.of("finish_reason","stop",
                        "message",Map.of("content",result.get())))));
                exchange.sendResponseHeaders(code.get(),output.length);
                exchange.getResponseBody().write(output);
            }
        });
        server.start();
        try {
            var client = new ChatJudge(Map.of("RAGDIFF_JUDGE_URL","http://127.0.0.1:"+server.getAddress().getPort()+"/v1/chat/completions",
                    "RAGDIFF_JUDGE_MODEL","mock","RAGDIFF_JUDGE_API_KEY","dummy"));
            assertEquals(valid,client.request(evidence));
            assertEquals("Bearer dummy",authorization.get());
            var request = Input.JSON.readTree(body.get());
            assertEquals("mock",request.get("model").textValue());
            assertEquals("system",request.at("/messages/0/role").textValue());
            assertEquals(evidence,Input.JSON.readValue(request.at("/messages/1/content").textValue(),Evidence.class));
            assertFalse(body.get().contains("dummy"));
            assertFalse(Input.JSON.writeValueAsString(client.info()).contains("dummy"));
            result.set("not json");
            assertThrows(IOException.class,() -> client.request(evidence));
            code.set(401);
            assertThrows(ChatJudge.HttpFailure.class,() -> client.request(evidence));
        } finally {
            server.stop(0);
        }
    }
}
