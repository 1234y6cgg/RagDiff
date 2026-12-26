package dev.ragdiff;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class InterfaceTest {
    private static final Path DEMO = Path.of("examples/demo.json");
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new EvaluationController()).build();

    @Test void demoReportMatchesKnownResults() throws Exception {
        mvc.perform(post("/api/evaluate").contentType(MediaType.APPLICATION_JSON).content(Files.readAllBytes(DEMO)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.passed").value(true))
                .andExpect(jsonPath("$.metrics.recall.count").value(14))
                .andExpect(jsonPath("$.metrics.abstention.candidate").value(0.75))
                .andExpect(jsonPath("$.metrics.p95Ms.candidate").value(1420))
                .andExpect(jsonPath("$.rows[8].candidateSignals[2]").value("NUMBER_MISMATCH"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "{", "{} {}", "{\"k\":1,\"k\":2}", "{\"k\":1.1}", "{\"cases\":[]}"})
    void rejectsBadJson(String body) throws Exception {
        mvc.perform(post("/api/evaluate").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").exists());
    }

    @ParameterizedTest
    @ValueSource(strings = {"latencyMs", "abstained", "answer", "retrieved", "citations"})
    void missingLogFieldsAreRejected(String field) throws Exception {
        var input = Input.JSON.readTree(DEMO.toFile());
        var baseline = (com.fasterxml.jackson.databind.node.ObjectNode) input.at("/cases/0/baseline");
        baseline.remove(field);
        String body = input.toString();
        mvc.perform(post("/api/evaluate").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
    }

    @Test void byteLimitAppliesBeforeParsing() throws Exception {
        var tooLarge = new java.io.ByteArrayInputStream(new byte[Input.LIMIT + 1]);
        var error = assertThrows(IllegalArgumentException.class, () -> Input.read(tooLarge));
        assertEquals("文件超过 5 MiB", error.getMessage());
    }

    @Test void cliAndApiProduceIdenticalReportsAndCliNeverOverwrites(@TempDir Path dir) throws Exception {
        var output = dir.resolve("results.json");
        String[] args = {"eval", DEMO.toString(), output.toString()};
        try (var quiet = new PrintStream(OutputStream.nullOutputStream())) {
            assertEquals(0, RagDiff.cli(args, quiet, quiet));
            var response = mvc.perform(post("/api/evaluate").contentType(MediaType.APPLICATION_JSON)
                    .content(Files.readAllBytes(DEMO))).andReturn().getResponse();
            assertEquals(Input.JSON.readTree(response.getContentAsByteArray()), Input.JSON.readTree(output.toFile()));
            assertEquals(1, RagDiff.cli(args, quiet, quiet));
            var failing = dir.resolve("failing.json");
            Files.writeString(failing, Files.readString(DEMO).replace("\"k\": 3", "\"k\": 1"));
            var failedReport = dir.resolve("failed.json");
            assertEquals(2, RagDiff.cli(new String[]{"eval", failing.toString(), failedReport.toString()}, quiet, quiet));
            assertFalse(Input.JSON.readTree(failedReport.toFile()).get("passed").booleanValue());
        }
    }
}
