package io.github.kehachopra.relayq.metrics;

import io.github.kehachopra.relayq.job.JobRepository;
import io.github.kehachopra.relayq.job.JobRepository.QueueStats;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Publishes queue size and lag. Runs with the API only, so workers do not all repeat the same query. */
@Component
@EnableScheduling
@ConditionalOnBooleanProperty("relayq.api.enabled")
public class QueueMetrics {
    private final JobRepository jobs;
    private volatile QueueStats stats = new QueueStats(0, 0, 0, 0);

    public QueueMetrics(JobRepository jobs, MeterRegistry registry) {
        this.jobs = jobs;
        Gauge.builder("relayq.queue.depth", () -> stats.queued()).tag("status", "queued").register(registry);
        Gauge.builder("relayq.queue.depth", () -> stats.running()).tag("status", "running").register(registry);
        Gauge.builder("relayq.queue.depth", () -> stats.dead()).tag("status", "dead").register(registry);
        Gauge.builder("relayq.queue.lag", () -> stats.lagSeconds()).baseUnit("seconds")
                .description("How long the oldest ready job has been waiting").register(registry);
    }

    @Scheduled(fixedDelayString = "${relayq.metrics.refresh:5s}")
    public void refresh() {
        stats = jobs.stats();
    }
}
