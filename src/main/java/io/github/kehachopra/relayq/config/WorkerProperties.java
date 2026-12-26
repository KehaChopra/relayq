package io.github.kehachopra.relayq.config;

import java.time.Duration;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param id           unique name of this worker process; random when not set
 * @param concurrency  most jobs this process runs at once
 * @param pollInterval how long to wait before asking again when the queue is empty
 * @param lease        how long a claim lasts unless renewed; running jobs renew it every third of this
 */
@ConfigurationProperties("relayq.worker")
public record WorkerProperties(boolean enabled, String id, int concurrency, Duration pollInterval, Duration lease) {
    public WorkerProperties {
        if (id == null || id.isBlank()) {
            id = "worker-" + UUID.randomUUID().toString().substring(0, 8);
        }
        if (concurrency < 1) {
            throw new IllegalArgumentException("relayq.worker.concurrency must be at least 1");
        }
    }
}
