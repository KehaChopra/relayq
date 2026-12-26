package io.github.kehachopra.relayq.job;

import java.time.Instant;
import java.util.UUID;

public record Job(UUID id, String idempotencyKey, String requestHash, String targetUrl, String payload,
                  JobStatus status, int attempts, int maxAttempts, Instant runAt, String lockedBy, long leaseToken,
                  String lastError, Instant createdAt, Instant finishedAt) {
}
