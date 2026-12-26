package io.github.kehachopra.relayq;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kehachopra.relayq.job.Job;
import io.github.kehachopra.relayq.job.JobRepository;
import io.github.kehachopra.relayq.job.JobStatus;
import io.github.kehachopra.relayq.job.Lease;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class LeaseTest extends IntegrationTest {
    private static final Duration LEASE = Duration.ofSeconds(30);
    @Autowired JobRepository jobs;

    private Job claimNew(int maxAttempts) {
        jobs.insertIfAbsent("job", "h", "http://localhost/hook", "{}", maxAttempts, 0);
        return claim("first");
    }

    private Job claim(String worker) {
        return jobs.claim(worker, 1, LEASE).getFirst();
    }

    private void expireLeases() {
        jdbc.update("UPDATE jobs SET lease_until = now() - interval '1 second'");
    }

    @Test
    void validLeaseIsNotRecovered() {
        claimNew(5);
        assertThat(jobs.recoverExpired(10)).isZero();
        assertThat(jobs.claim("second", 1, LEASE)).isEmpty();
    }

    @Test
    void lateResultFromAStaleWorkerIsIgnored() {
        Job stale = claimNew(5);
        expireLeases();
        assertThat(jobs.recoverExpired(10)).isEqualTo(1);
        Job current = claim("second");

        assertThat(jobs.markSucceeded(stale)).isFalse();
        assertThat(jobs.markDead(stale, "late")).isFalse();
        assertThat(jobs.scheduleRetry(stale, Duration.ZERO, "late")).isFalse();
        assertThat(jobs.renew(List.of(Lease.of(stale)), LEASE)).isEmpty();
        assertThat(jobs.findById(stale.id()).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);

        assertThat(jobs.markSucceeded(current)).isTrue();
    }

    /** After a manual retry, attempts restarts at 1 with the same worker. Only the token tells them apart. */
    @Test
    void manualRetryDoesNotMakeAnOldClaimValidAgain() {
        Job old = claimNew(1);
        jobs.markDead(old, "failed");
        jobs.requeueDead(old.id());
        Job fresh = claim("first");

        assertThat(fresh.attempts()).isEqualTo(old.attempts());
        assertThat(jobs.markSucceeded(old)).isFalse();
        assertThat(jobs.markSucceeded(fresh)).isTrue();
    }

    @Test
    void renewingKeepsTheJob() {
        Job job = claimNew(5);
        jdbc.update("UPDATE jobs SET lease_until = now() + interval '1 second'");
        assertThat(jobs.renew(List.of(Lease.of(job)), LEASE)).containsExactly(Lease.of(job));
        assertThat(jdbc.queryForObject("SELECT lease_until > now() + interval '20 seconds' FROM jobs",
                Boolean.class)).isTrue();
    }

    @Test
    void jobThatKeepsCrashingWorkersEndsUpDead() {
        Job job = claimNew(1);
        expireLeases();
        jobs.recoverExpired(10);
        Job dead = jobs.findById(job.id()).orElseThrow();
        assertThat(dead.status()).isEqualTo(JobStatus.DEAD);
        assertThat(dead.lastError()).contains("lease expired", "first");
    }
}
