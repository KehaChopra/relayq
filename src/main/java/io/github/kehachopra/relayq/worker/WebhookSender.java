package io.github.kehachopra.relayq.worker;

import io.github.kehachopra.relayq.config.WebhookProperties;
import io.github.kehachopra.relayq.job.Job;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;

/** Delivers one job as a signed HTTP POST. Redirects are not followed, so the host allowlist holds. */
@Component
@ConditionalOnBooleanProperty("relayq.worker.enabled")
public class WebhookSender {
    private final HttpClient http;
    private final WebhookProperties config;

    public WebhookSender(WebhookProperties config) {
        if (config.secret() == null || config.secret().isBlank()) {
            throw new IllegalStateException("Set RELAYQ_WEBHOOK_SECRET before starting a worker");
        }
        this.config = config;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(config.timeout()).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public void send(Job job) throws DeliveryException, InterruptedException {
        URI target = URI.create(job.targetUrl());
        if (!config.allows(target)) {
            // Checked again here because the allowlist may have changed since the job was submitted.
            throw new DeliveryException("target host is not on the allowlist", true);
        }
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        HttpRequest request = HttpRequest.newBuilder(target)
                .header("Content-Type", "application/json")
                .header("X-RelayQ-Job-Id", job.id().toString())
                .header("X-RelayQ-Attempt", String.valueOf(job.attempts()))
                .header("X-RelayQ-Timestamp", timestamp)
                .header("X-RelayQ-Signature", "sha256=" + sign(config.secret(), timestamp + "." + job.payload()))
                .POST(HttpRequest.BodyPublishers.ofString(job.payload()))
                .build();
        int status = exchange(request);
        if (status >= 200 && status < 300) {
            return;
        }
        boolean worthRetrying = status >= 500 || status == 408 || status == 429;
        throw new DeliveryException("HTTP " + status, !worthRetrying);
    }

    /** The timeout covers the whole exchange, including a receiver that sends its body very slowly. */
    private int exchange(HttpRequest request) throws DeliveryException, InterruptedException {
        CompletableFuture<HttpResponse<Void>> response =
                http.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        try {
            return response.get(config.timeout().toMillis(), TimeUnit.MILLISECONDS).statusCode();
        } catch (TimeoutException e) {
            throw new DeliveryException("timed out after " + config.timeout().toMillis() + " ms", false);
        } catch (ExecutionException e) {
            throw new DeliveryException(e.getCause().getClass().getSimpleName(), false);
        } finally {
            response.cancel(true);
        }
    }

    public static String sign(String secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
