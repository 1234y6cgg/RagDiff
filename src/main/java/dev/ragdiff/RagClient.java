package dev.ragdiff;

import java.io.IOException;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class RagClient {
    record Query(String id, String question, int topK) {}
    record Answer(String id, List<String> retrieved, String answer, boolean abstained, List<String> citations,
                  Map<String, String> contexts, Integer latencyMs, JsonNode trace) {
        Answer(String id,List<String> retrieved,String answer,boolean abstained,List<String> citations,
               Map<String,String> contexts,Integer latencyMs) {
            this(id,retrieved,answer,abstained,citations,contexts,latencyMs,null);
        }
    }
    record Outcome(Experiment.Run run, String error, int attempts, int elapsedMs, Pipeline.Capture capture) {
        Outcome(Experiment.Run run,String error,int attempts,int elapsedMs) {
            this(run,error,attempts,elapsedMs,null);
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI uri;
    private final String key;
    private final AtomicBoolean blocked = new AtomicBoolean();

    RagClient(String url, String key) {
        try {
            uri = URI.create(url.strip());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("RAG 接口地址格式错误");
        }
        boolean local = uri.getHost() != null && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || (local && "http".equals(uri.getScheme())))) {
            throw new IllegalArgumentException("请使用 HTTPS 或本机 HTTP 的完整 RAG 接口地址，禁止 URL 凭据和查询参数");
        }
        this.key = key.strip();
        if (this.key.chars().anyMatch(c -> c <= 32 || c >= 127)) throw new IllegalArgumentException("RAG 密钥格式错误");
    }

    static RagClient configured(Map<String,String> env, String side) {
        String prefix = "RAGDIFF_" + side;
        String url = env.getOrDefault(prefix + "_URL", "");
        if (url.isBlank()) throw new IllegalArgumentException("请配置 " + prefix + "_URL");
        return new RagClient(url, env.getOrDefault(prefix + "_API_KEY", ""));
    }

    String host() { return uri.getAuthority(); }

    Outcome call(BatchPlan.Question q, BatchPlan plan, String requestId, boolean judge, AtomicInteger attempts)
            throws InterruptedException {
        long start = System.nanoTime();
        var pipeline = new Pipeline();
        int count = 0;
        String error;
        do {
            if (blocked.get()) return new Outcome(null, "ENDPOINT_STOPPED", count, elapsed(start),pipeline.snapshot());
            if (Thread.interrupted()) throw new InterruptedException();
            count++;
            attempts.incrementAndGet();
            String span=Pipeline.span();
            int offset=elapsed(start);
            JsonNode remote=null;
            try {
                var query = new Query(q.id(), q.question(), plan.k());
                var builder = HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                        .header("Idempotency-Key", requestId)
                        .header("traceparent",pipeline.parent(span))
                        .timeout(Duration.ofMillis(plan.timeoutMs()))
                        .POST(HttpRequest.BodyPublishers.ofByteArray(Input.JSON.writeValueAsBytes(query)));
                if (!key.isEmpty()) builder.header("Authorization", "Bearer " + key);
                var response = send(builder.build(), plan.timeoutMs());
                int status = response.statusCode();
                int ms=elapsed(start);
                JsonNode body=null;
                if (response.body().length>0) {
                    try { body=Input.JSON.readTree(response.body()); }
                    catch (IOException ignored) { /* The answer parser reports invalid JSON. */ }
                    if (body!=null) remote=body.get("trace");
                }
                if (status == 200) {
                    var parsed=parse(body,response.body().length,q.id(),judge,count,ms);
                    pipeline.add(span,offset,ms,parsed.error,remote);
                    return new Outcome(parsed.run,parsed.error,count,ms,pipeline.snapshot());
                }
                error = "HTTP_" + status;
                if (status == 401 || status == 403 || status == 429) blocked.set(true);
                if (status != 502 && status != 503 && status != 504) {
                    pipeline.add(span,offset,ms,error,remote);
                    break;
                }
            } catch (HttpTimeoutException | TimeoutException ex) {
                error = "TIMEOUT";
            } catch (IOException ex) {
                error = "NETWORK";
            }
            pipeline.add(span,offset,elapsed(start),error,remote);
            if (count <= plan.retries()) Thread.sleep(150L * count);
        } while (count <= plan.retries());
        return new Outcome(null, error, count, elapsed(start),pipeline.snapshot());
    }

    private static HttpResponse<byte[]> send(HttpRequest request, int timeout)
            throws InterruptedException, IOException, TimeoutException {
        var pending = HTTP.sendAsync(request, info -> new LimitedBody());
        try {
            return pending.get(timeout, TimeUnit.MILLISECONDS);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof HttpTimeoutException timeoutException) throw timeoutException;
            throw new IOException("RAG request failed");
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }

    private Outcome parse(JsonNode body,int length, String id, boolean judge, int count, int ms) {
        if (length == 0) return new Outcome(null, "EMPTY_OR_OVERSIZED", count, ms);
        try {
            var reply = Input.JSON.treeToValue(body, Answer.class);
            if (reply == null) throw new IllegalArgumentException();
            if (reply.id != null && !reply.id.equals(id)) return new Outcome(null, "ID_MISMATCH", count, ms);
            var run = new Experiment.Run(reply.retrieved, reply.answer, reply.abstained,
                    reply.citations, ms, reply.contexts);
            Experiment.run(run, "response.");
            if (judge && !run.abstained() && (run.contexts() == null ||
                    (run.contexts().isEmpty() && !run.retrieved().isEmpty()))) {
                return new Outcome(null, "MISSING_CONTEXTS", count, ms);
            }
            return new Outcome(run, null, count, ms);
        } catch (IOException | IllegalArgumentException ex) {
            return new Outcome(null, "INVALID_RESPONSE", count, ms);
        }
    }

    private static int elapsed(long start) {
        return (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    // Bound the body during transfer, including chunked responses without Content-Length.
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        private Flow.Subscription subscription;

        public CompletionStage<byte[]> getBody() { return result; }
        public void onSubscribe(Flow.Subscription sub) { subscription = sub; sub.request(1); }
        public void onError(Throwable t) { result.completeExceptionally(t); }
        public void onComplete() { result.complete(bytes.toByteArray()); }
        public void onNext(List<ByteBuffer> parts) {
            for (ByteBuffer buf : parts) {
                if (buf.remaining() > 256 * 1024 - bytes.size()) {
                    result.complete(new byte[0]);
                    subscription.cancel();
                    return;
                }
                byte[] block = new byte[buf.remaining()];
                buf.get(block);
                bytes.writeBytes(block);
            }
            subscription.request(1);
        }
    }
}
