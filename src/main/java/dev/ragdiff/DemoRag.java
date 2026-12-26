package dev.ragdiff;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/** Synthetic answer replay over real loopback HTTP. No credentials or network configuration needed. */
final class DemoRag implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService pool = Executors.newFixedThreadPool(16);
    private final Map<String, Experiment.Sample> examples;

    static BatchPlan plan(Integer concurrency) throws IOException {
        try (var in = new ClassPathResource("static/examples/suite.json").getInputStream()) {
            var p = Input.read(in, BatchPlan.class);
            return new BatchPlan(p.name(), p.baseline(), p.candidate(), p.k(), p.gate(),
                    concurrency == null ? p.concurrency() : concurrency, p.timeoutMs(), p.retries(), p.cases());
        }
    }

    DemoRag() throws IOException {
        try (var in = new ClassPathResource("static/examples/demo.json").getInputStream()) {
            examples = Input.read(in).cases().stream().collect(Collectors.toMap(Experiment.Sample::id, s -> s));
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 32);
        server.setExecutor(pool);
        server.createContext("/baseline", exchange -> handle(exchange, true));
        server.createContext("/candidate", exchange -> handle(exchange, false));
        server.start();
    }

    RagClient client(String side) {
        return new RagClient("http://127.0.0.1:" + server.getAddress().getPort() + "/" + side, "");
    }

    private void handle(HttpExchange exchange, boolean baseline) throws IOException {
        try (exchange) {
            var query = Input.read(exchange.getRequestBody(), RagClient.Query.class);
            var item = examples.get(query.id());
            if (item == null || !item.question().equals(query.question())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            var run = baseline ? item.baseline() : item.candidate();
            try {
                Thread.sleep(120 + run.latencyMs() % 200);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            // Explicitly synthetic stage timings. The outer HTTP duration is measured by RagClient.
            var traceId=exchange.getRequestHeaders().getFirst("traceparent").split("-")[1];
            var top=run.retrieved().stream().limit(query.topK()).toList();
            var pool=run.retrieved();
            var trace=new Pipeline.Remote(traceId,java.util.List.of(
                    new Pipeline.Span("rewrite",null,Pipeline.Stage.REWRITE,0,6,Pipeline.Status.OK,null),
                    new Pipeline.Span("embed",null,Pipeline.Stage.EMBED,6,11,Pipeline.Status.OK,null),
                    new Pipeline.Span("search",null,Pipeline.Stage.RETRIEVE,17,21,Pipeline.Status.OK,pool),
                    new Pipeline.Span("rank",null,Pipeline.Stage.RERANK,38,17,Pipeline.Status.OK,top),
                    new Pipeline.Span("context",null,Pipeline.Stage.CONTEXT,55,5,Pipeline.Status.OK,top),
                    new Pipeline.Span("generate",null,Pipeline.Stage.GENERATE,60,55,Pipeline.Status.OK,null)));
            var answer = new RagClient.Answer(item.id(), run.retrieved().stream().limit(query.topK()).toList(),
                    run.answer(), run.abstained(), run.citations(), null, null,Input.JSON.valueToTree(trace));
            byte[] bytes = Input.JSON.writeValueAsBytes(answer);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    public void close() {
        server.stop(0);
        pool.shutdownNow();
    }
}
