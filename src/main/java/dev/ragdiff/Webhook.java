package dev.ragdiff;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** A server-owned destination. Never accept a destination or secret from an API caller. */
final class Webhook {
    private final URI uri;
    private final String secret;
    private final HttpClient client;

    Webhook(Map<String,String> env) {
        String url=env.getOrDefault("RAGDIFF_WEBHOOK_URL","").strip();
        secret=env.getOrDefault("RAGDIFF_WEBHOOK_SECRET","");
        try {
            uri=url.isEmpty() ? null : URI.create(url);
            if (uri!=null && (uri.getHost()==null || uri.getRawUserInfo()!=null || uri.getRawFragment()!=null
                    || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())
                    && Set.of("127.0.0.1","[::1]").contains(uri.getHost())))) throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Webhook 需要 HTTPS 地址，本机调试可用 http://127.0.0.1");
        }
        client=uri==null ? null : HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    boolean configured() { return uri!=null; }

    boolean send(MonitorStore.Event event) {
        if (!configured()) return false;
        try {
            byte[] body=Input.JSON.writeValueAsBytes(event);
            var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                    .header("Content-Type","application/json").header("X-RagDiff-Event",event.eventId())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            if (!secret.isBlank()) {
                Mac mac=Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
                request.header("X-RagDiff-Signature","sha256="+HexFormat.of().formatHex(mac.doFinal(body)));
            }
            var response=client.send(request.build(),HttpResponse.BodyHandlers.ofInputStream());
            response.body().close();
            return response.statusCode()/100==2;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | java.security.GeneralSecurityException ignored) {
            // Persist failed attempts without logging webhook URLs, tokens or response bodies.
        }
        return false;
    }
}
