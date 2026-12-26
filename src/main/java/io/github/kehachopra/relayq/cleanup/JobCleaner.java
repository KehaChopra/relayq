package io.github.kehachopra.relayq.cleanup;

import io.github.kehachopra.relayq.config.RetentionProperties;
import io.github.kehachopra.relayq.job.JobRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes old succeeded jobs so the table does not grow forever. Dead jobs are kept for inspection.
 * Runs with the API. Several API servers can run it at once, because each batch skips locked rows.
 */
@Component
@ConditionalOnBooleanProperty("relayq.api.enabled")
public class JobCleaner {
    private static final Logger log = LoggerFactory.getLogger(JobCleaner.class);

    private final JobRepository jobs;
    private final RetentionProperties config;
    private final Counter deletedJobs;

    public JobCleaner(JobRepository jobs, RetentionProperties config, MeterRegistry metrics) {
        this.jobs = jobs;
        this.config = config;
        this.deletedJobs = metrics.counter("relayq.jobs.deleted");
    }

    /** Each batch commits on its own, so no transaction is long and an interrupted run loses nothing. */
    @Scheduled(fixedDelayString = "${relayq.retention.interval}")
    public void clean() {
        long total = 0;
        int deleted;
        do {
            deleted = jobs.deleteSucceeded(config.keep(), config.batchSize());
            deletedJobs.increment(deleted);
            total += deleted;
        } while (deleted == config.batchSize() && !Thread.currentThread().isInterrupted());
        if (total > 0) {
            log.info("Deleted {} old jobs", total);
        }
    }
}
