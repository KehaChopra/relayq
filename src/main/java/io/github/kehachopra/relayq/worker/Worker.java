package io.github.kehachopra.relayq.worker;

import io.github.kehachopra.relayq.config.WorkerProperties;
import io.github.kehachopra.relayq.job.Job;
import io.github.kehachopra.relayq.job.JobRepository;
import io.github.kehachopra.relayq.job.Lease;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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
    private static final int RECOVERY_BATCH = 500;

    private final JobRepository jobs;
    private final WebhookSender sender;
    private final Backoff backoff;
    private final WorkerProperties config;
    private final MeterRegistry metrics;
    private final Counter recoveredJobs;
    private final Semaphore slots;
    private volatile boolean running;
    private final Set<Running> inFlight = ConcurrentHashMap.newKeySet();
    private Thread poller;
    private ScheduledExecutorService leaseKeeper;
    private ExecutorService executor;

    public Worker(JobRepository jobs, WebhookSender sender, Backoff backoff, WorkerProperties config,
                  MeterRegistry metrics) {
        this.jobs = jobs;
        this.sender = sender;
        this.backoff = backoff;
        this.config = config;
        this.metrics = metrics;
        this.recoveredJobs = metrics.counter("relayq.jobs.recovered");
        this.slots = new Semaphore(config.concurrency());
    }

    @Override
    public void start() {
        running = true;
        executor = Executors.newVirtualThreadPerTaskExecutor();
        leaseKeeper = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("lease-keeper").factory());
        long interval = config.lease().toMillis() / 3;
        leaseKeeper.scheduleWithFixedDelay(this::keepLeases, interval, interval, TimeUnit.MILLISECONDS);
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
                    List<Job> batch = jobs.claim(config.id(), free, config.lease());
                    claimed = batch.size();
                    for (Job job : batch) {
                        Running task = new Running(job);
                        inFlight.add(task); // Added before it starts, so its lease is always renewed.
                        executor.execute(() -> run(task));
                    }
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

    private void run(Running task) {
        Job job = task.job;
        task.thread = Thread.currentThread();
        Timer.Sample timer = Timer.start(metrics);
        String outcome = "error";
        try {
            sender.send(job);
            outcome = outcome(job, jobs.markSucceeded(job), "succeeded");
        } catch (DeliveryException e) {
            if (e.isPermanent() || job.attempts() >= job.maxAttempts()) {
                outcome = outcome(job, jobs.markDead(job, e.getMessage()), "dead");
            } else {
                outcome = outcome(job,
                        jobs.scheduleRetry(job, backoff.delay(job.attempts()), e.getMessage()), "retried");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("Could not record the result of job {}", job.id(), e);
        } finally {
            timer.stop(metrics.timer("relayq.delivery", "outcome", outcome));
            inFlight.remove(task);
            slots.release();
        }
    }

    private static String outcome(Job job, boolean recorded, String result) {
        if (!recorded) {
            log.warn("Ignored a late result for job {}: its lease was taken over", job.id());
            return "stale";
        }
        return result;
    }

    /** Renews running jobs, stops any this worker has lost, and recovers jobs from crashed workers. */
    private void keepLeases() {
        try {
            List<Running> held = List.copyOf(inFlight);
            if (!held.isEmpty()) {
                Set<Lease> renewed = jobs.renew(held.stream().map(t -> Lease.of(t.job)).toList(), config.lease());
                for (Running task : held) {
                    // Jobs that finished meanwhile are not renewed either, but they have left inFlight.
                    if (!renewed.contains(Lease.of(task.job)) && inFlight.contains(task) && task.thread != null) {
                        log.warn("Lost the lease on job {}, stopping it", task.job.id());
                        task.thread.interrupt();
                    }
                }
            }
            int recovered = jobs.recoverExpired(RECOVERY_BATCH);
            if (recovered > 0) {
                recoveredJobs.increment(recovered);
                log.warn("Recovered {} jobs with expired leases", recovered);
            }
        } catch (RuntimeException e) {
            // Must not escape: the scheduler would silently stop calling this method.
            log.error("Lease maintenance failed, trying again", e);
        }
    }

    private void pause() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Stops claiming, then gives running jobs time to finish. Anything left is recovered via its lease. */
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
        } finally {
            leaseKeeper.shutdownNow(); // Last, so jobs still finishing keep their leases.
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** A plain class, not a record, so each claim counts as distinct in the in-flight set. */
    private static final class Running {
        private final Job job;
        private volatile Thread thread;

        private Running(Job job) {
            this.job = job;
        }
    }
}
