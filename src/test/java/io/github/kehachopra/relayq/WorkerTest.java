package io.github.kehachopra.relayq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.kehachopra.relayq.job.Job;
import io.github.kehachopra.relayq.job.JobRepository;
import io.github.kehachopra.relayq.job.JobStatus;
import io.github.kehachopra.relayq.receiver.TestReceiver;
import io.github.kehachopra.relayq.worker.WebhookSender;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {"relayq.worker.enabled=true", "relayq.worker.poll-interval=20ms",
        "relayq.retry.base-delay=10ms", "relayq.worker.lease=600ms"})
class WorkerTest extends IntegrationTest {
    @Autowired JobRepository jobs;

    private Job submitTo(String url, int maxAttempts) {
        return jobs.insertIfAbsent(UUID.randomUUID().toString(), "h", url, "{\"order\": 42}", maxAttempts, 0)
                .orElseThrow();
    }

    private Job awaitStatus(Job job, JobStatus status) {
        return await().atMost(Duration.ofSeconds(10))
                .until(() -> jobs.findById(job.id()).orElseThrow(), j -> j.status() == status);
    }

    @Test
    void deliversAJobWithAValidSignature() throws Exception {
        try (var receiver = new TestReceiver(0, 0, attempt -> 200)) {
            Job done = awaitStatus(submitTo(receiver.url(), 5), JobStatus.SUCCEEDED);
            assertThat(done.attempts()).isEqualTo(1);
            assertThat(done.finishedAt()).isNotNull();
            var delivery = receiver.last();
            assertThat(delivery.body()).isEqualTo("{\"order\": 42}");
            assertThat(delivery.signature()).isEqualTo("sha256="
                    + WebhookSender.sign("test-secret", delivery.timestamp() + "." + delivery.body()));
        }
    }

    @Test
    void retriesUntilTheReceiverRecovers() throws Exception {
        try (var receiver = new TestReceiver(0, 0, attempt -> attempt < 3 ? 503 : 200)) {
            Job done = awaitStatus(submitTo(receiver.url(), 5), JobStatus.SUCCEEDED);
            assertThat(done.attempts()).isEqualTo(3);
            assertThat(receiver.total()).isEqualTo(1);
        }
    }

    @Test
    void jobIsDeadAfterItsLastAttemptAndCanBeRetriedByHand() throws Exception {
        AtomicInteger status = new AtomicInteger(503);
        try (var receiver = new TestReceiver(0, 0, attempt -> status.get())) {
            Job dead = awaitStatus(submitTo(receiver.url(), 3), JobStatus.DEAD);
            assertThat(dead.attempts()).isEqualTo(3);
            assertThat(dead.lastError()).isEqualTo("HTTP 503");

            status.set(200);
            HttpRequest.Builder retry = request("/jobs/" + dead.id() + "/retry")
                    .POST(HttpRequest.BodyPublishers.noBody());
            assertThat(send(retry).statusCode()).isEqualTo(200);
            awaitStatus(dead, JobStatus.SUCCEEDED);
            assertThat(send(retry).statusCode()).as("already succeeded").isEqualTo(409);
        }
    }

    @Test
    void jobLongerThanItsLeaseIsRenewedAndDeliveredOnce() throws Exception {
        try (var receiver = new TestReceiver(0, 2000, attempt -> 200)) {
            Job done = awaitStatus(submitTo(receiver.url(), 5), JobStatus.SUCCEEDED);
            assertThat(done.attempts()).isEqualTo(1);
            assertThat(receiver.total()).isEqualTo(1);
        }
    }

    @Test
    void picksUpAJobLeftBehindByACrashedWorker() throws Exception {
        try (var receiver = new TestReceiver(0, 0, attempt -> 200)) {
            UUID id = jdbc.queryForObject("""
                    INSERT INTO jobs (idempotency_key, request_hash, target_url, payload, max_attempts,
                                      status, attempts, locked_by, lease_token, lease_until)
                    VALUES ('left', 'h', ?, '{}', 5, 'RUNNING', 1, 'crashed', 1, now() - interval '1 second')
                    RETURNING id""", UUID.class, receiver.url());
            Job done = awaitStatus(jobs.findById(id).orElseThrow(), JobStatus.SUCCEEDED);
            assertThat(done.attempts()).isEqualTo(2);
        }
    }

    @Test
    void publishesMetrics() throws Exception {
        try (var receiver = new TestReceiver(0, 0, attempt -> 200)) {
            awaitStatus(submitTo(receiver.url(), 5), JobStatus.SUCCEEDED);
        }
        URI uri = URI.create("http://localhost:" + env.getProperty("local.management.port") + "/actuator/prometheus");
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(send(HttpRequest.newBuilder(uri)).body())
                        .contains("relayq_delivery_seconds_count{outcome=\"succeeded\"}",
                                "relayq_queue_depth{status=\"dead\"}", "relayq_queue_lag_seconds"));
    }

    @Test
    void unreachableReceiverIsRetried() {
        Job dead = awaitStatus(submitTo("http://localhost:1/hook", 2), JobStatus.DEAD);
        assertThat(dead.attempts()).isEqualTo(2);
        assertThat(dead.lastError()).isEqualTo("ConnectException");
    }

    @Test
    void rejectedDeliveryIsDeadStraightAway() throws Exception {
        try (var receiver = new TestReceiver(0, 0, attempt -> 400)) {
            Job dead = awaitStatus(submitTo(receiver.url(), 5), JobStatus.DEAD);
            assertThat(dead.attempts()).isEqualTo(1);
            assertThat(dead.lastError()).isEqualTo("HTTP 400");
        }
    }
}
