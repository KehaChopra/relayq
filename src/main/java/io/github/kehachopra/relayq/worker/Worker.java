package io.github.kehachopra.relayq.worker;

import io.github.kehachopra.relayq.config.WorkerProperties;
import io.github.kehachopra.relayq.job.Job;
import io.github.kehachopra.relayq.job.JobRepository;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * One thread claims jobs and hands each to a virtual thread. The semaphore holds one permit per free
 * slot, so the worker only claims what it can start immediately.
 */
@Component
@ConditionalOnBooleanProperty("relayq.worker.enabled")
public class Worker implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(Worker.class);
    private static final int SHUTDOWN_SECONDS = 20;

    private final JobRepository jobs;
    private final WebhookSender sender;
    private final Backoff backoff;
    private final WorkerProperties config;
    private final Semaphore slots;
    private volatile boolean running;
    private Thread poller;
    private ExecutorService executor;

    public Worker(JobRepository jobs, WebhookSender sender, Backoff backoff, WorkerProperties config) {
        this.jobs = jobs;
        this.sender = sender;
        this.backoff = backoff;
        this.config = config;
        this.slots = new Semaphore(config.concurrency());
    }

    @Override
    public void start() {
        running = true;
        executor = Executors.newVirtualThreadPerTaskExecutor();
        poller = Thread.ofPlatform().name("job-poller").start(this::poll);
        log.info("{} started with {} slots", config.id(), config.concurrency());
    }

    private void poll() {
        while (running) {
            try {
                slots.acquire();
                int free = 1 + slots.drainPermits();
                int claimed = 0;
                try {
                    List<Job> batch = jobs.claim(config.id(), free);
                    claimed = batch.size();
                    batch.forEach(job -> executor.execute(() -> run(job)));
                } finally {
                    slots.release(free - claimed);
                }
                if (claimed == 0) {
                    Thread.sleep(config.pollInterval());
                }
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                log.error("Claiming jobs failed, trying again", e);
                pause();
            }
        }
    }

    private void run(Job job) {
        try {
            sender.send(job);
            jobs.markSucceeded(job);
        } catch (DeliveryException e) {
            if (e.isPermanent() || job.attempts() >= job.maxAttempts()) {
                jobs.markDead(job, e.getMessage());
            } else {
                jobs.scheduleRetry(job, backoff.delay(job.attempts()), e.getMessage());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("Could not record the result of job {}", job.id(), e);
        } finally {
            slots.release();
        }
    }

    private void pause() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Stops claiming, then gives running jobs time to finish. */
    @Override
    public void stop() {
        running = false;
        poller.interrupt();
        try {
            poller.join();
            executor.shutdown();
            if (!executor.awaitTermination(SHUTDOWN_SECONDS, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
