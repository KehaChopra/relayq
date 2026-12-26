package io.github.kehachopra.relayq.api;

import io.github.kehachopra.relayq.job.Job;
import io.github.kehachopra.relayq.job.JobStatus;
import java.time.Instant;
import java.util.UUID;

/** Public view of a job. Leaves out internal fields such as the request hash and worker name. */
public record JobResponse(UUID id, String idempotencyKey, String targetUrl, JobStatus status, int attempts,
                          int maxAttempts, Instant runAt, String lastError, Instant createdAt,
                          Instant finishedAt) {
    static JobResponse from(Job job) {
        return new JobResponse(job.id(), job.idempotencyKey(), job.targetUrl(), job.status(), job.attempts(),
                job.maxAttempts(), job.runAt(), job.lastError(), job.createdAt(), job.finishedAt());
    }
}
