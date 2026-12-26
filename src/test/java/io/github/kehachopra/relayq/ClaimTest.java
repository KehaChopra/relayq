package io.github.kehachopra.relayq;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kehachopra.relayq.job.Job;
import io.github.kehachopra.relayq.job.JobRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ClaimTest extends IntegrationTest {
    private static final Duration LEASE = Duration.ofSeconds(30);
    @Autowired JobRepository jobs;

    @Test
    void competingWorkersNeverClaimTheSameJob() throws Exception {
        for (int i = 0; i < 500; i++) {
            jobs.insertIfAbsent("job-" + i, "h", "http://localhost/hook", "{}", 5, 0);
        }
        List<Future<List<UUID>>> workers = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (int w = 0; w < 8; w++) {
                String name = "w" + w;
                workers.add(pool.submit(() -> {
                    List<UUID> mine = new ArrayList<>();
                    List<Job> batch;
                    while (!(batch = jobs.claim(name, 7, LEASE)).isEmpty()) {
                        batch.forEach(job -> mine.add(job.id()));
                    }
                    return mine;
                }));
            }
        }
        List<UUID> all = new ArrayList<>();
        for (Future<List<UUID>> worker : workers) {
            all.addAll(worker.get());
        }
        assertThat(all).hasSize(500).doesNotHaveDuplicates();
    }

    @Test
    void delayedJobsAreNotClaimedEarly() {
        jobs.insertIfAbsent("later", "h", "http://localhost/hook", "{}", 5, 60);
        assertThat(jobs.claim("w", 10, LEASE)).isEmpty();
    }
}
