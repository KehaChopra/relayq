package io.github.kehachopra.relayq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.kehachopra.relayq.job.Job;
import io.github.kehachopra.relayq.job.JobRepository;
import io.github.kehachopra.relayq.job.JobStatus;
import io.github.kehachopra.relayq.receiver.TestReceiver;
import io.github.kehachopra.relayq.worker.WebhookSender;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {"relayq.worker.enabled=true", "relayq.worker.poll-interval=20ms"})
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
    void rejectedDeliveryIsDeadStraightAway() throws Exception {
        try (var receiver = new TestReceiver(0, 0, attempt -> 400)) {
            Job dead = awaitStatus(submitTo(receiver.url(), 5), JobStatus.DEAD);
            assertThat(dead.attempts()).isEqualTo(1);
            assertThat(dead.lastError()).isEqualTo("HTTP 400");
        }
    }
}
