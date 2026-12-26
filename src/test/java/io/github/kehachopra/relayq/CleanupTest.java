package io.github.kehachopra.relayq;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kehachopra.relayq.cleanup.JobCleaner;
import io.github.kehachopra.relayq.job.JobRepository;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {"relayq.retention.keep=7d", "relayq.retention.batch-size=10"})
class CleanupTest extends IntegrationTest {
    private static final Duration WEEK = Duration.ofDays(7);
    @Autowired JobRepository jobs;
    @Autowired JobCleaner cleaner;

    private void insert(String prefix, int count, String status, int finishedDaysAgo) {
        jdbc.update("""
                INSERT INTO jobs (idempotency_key, request_hash, target_url, payload, max_attempts, status,
                                  created_at, finished_at, lease_until)
                SELECT ? || n, 'h', 'http://localhost/hook', '{}', 5, ?, now() - interval '30 days',
                       CASE WHEN ? >= 0 THEN now() - ? * interval '1 day' END,
                       CASE WHEN ? = 'RUNNING' THEN now() + interval '1 minute' END
                FROM generate_series(1, ?) n""",
                prefix, status, finishedDaysAgo, finishedDaysAgo, status, count);
    }

    @Test
    void deletesOnlyOldSucceededJobs() {
        insert("old", 35, "SUCCEEDED", 8); // More than three batches
        insert("recent", 1, "SUCCEEDED", 6);
        insert("dead", 1, "DEAD", 8);
        insert("queued", 1, "QUEUED", -1);
        insert("running", 1, "RUNNING", -1);

        cleaner.clean();

        assertThat(jdbc.queryForList("SELECT idempotency_key FROM jobs", String.class))
                .containsExactlyInAnyOrder("recent1", "dead1", "queued1", "running1");
    }

    @Test
    void neverDeletesMoreThanTheLimit() {
        insert("old", 25, "SUCCEEDED", 8);
        assertThat(jobs.deleteSucceeded(WEEK, 10)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM jobs", Integer.class)).isEqualTo(15);
    }

    @Test
    void twoCleanersShareTheWork() throws Exception {
        insert("old", 2000, "SUCCEEDED", 8);
        Callable<Integer> cleanUp = () -> {
            int total = 0;
            int deleted;
            while ((deleted = jobs.deleteSucceeded(WEEK, 10)) > 0) {
                total += deleted;
            }
            return total;
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(cleanUp);
            var second = pool.submit(cleanUp);
            assertThat(first.get() + second.get()).isEqualTo(2000);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM jobs", Integer.class)).isZero();
    }

    @Test
    void anIdempotencyKeyCanBeUsedAgainAfterCleanup() throws Exception {
        insert("key", 1, "SUCCEEDED", 8);
        String body = """
                {"targetUrl":"http://localhost:9/hook","payload":{}}""";
        assertThat(submit("key1", body).statusCode()).as("still blocked").isEqualTo(409);
        cleaner.clean();
        assertThat(submit("key1", body).statusCode()).isEqualTo(201);
    }
}
