package io.github.kehachopra.relayq.job;

import java.util.UUID;

/** Identifies one particular claim of a job. */
public record Lease(UUID jobId, long token) {
    public static Lease of(Job job) {
        return new Lease(job.id(), job.leaseToken());
    }
}
