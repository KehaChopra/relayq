package io.github.kehachopra.relayq.experiments;

import io.github.kehachopra.relayq.job.JobRepository;
import io.github.kehachopra.relayq.receiver.TestReceiver;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Measures RelayQ with real, separate worker processes against a real PostgreSQL server.
 * Started by scripts/experiments.sh; not part of the test suite.
 */
public final class Experiments implements AutoCloseable {
    private static final int SLOTS = 16;
    private static final int RECEIVER_LATENCY_MS = 50;
    private static final String API_KEY = "experiment";
    private static final Path LOGS = Path.of("target", "experiments");

    private final EmbeddedPostgres postgres;
    private final JdbcTemplate jdbc;
    private final List<Process> processes = new ArrayList<>();
    private final Map<Path, Process> starting = new HashMap<>();

    private Experiments() throws IOException {
        Files.createDirectories(LOGS);
        // The embedded server is tuned for quick tests. Put back the settings that make commits durable.
        postgres = EmbeddedPostgres.builder()
                .setServerConfig("fsync", "on")
                .setServerConfig("synchronous_commit", "on")
                .setServerConfig("full_page_writes", "on")
                .start();
        jdbc = new JdbcTemplate(postgres.getPostgresDatabase());
        Flyway.configure().dataSource(postgres.getPostgresDatabase()).load().migrate();
    }

    public static void main(String[] args) throws Exception {
        String name = args[0];
        String report;
        try (Experiments run = new Experiments()) {
            report = switch (name) {
                case "scaling" -> run.scaling();
                case "crash" -> run.crash();
                case "index" -> run.index();
                case "load" -> run.load();
                case "cleanup" -> run.cleanup();
                default -> throw new IllegalArgumentException("unknown experiment " + name);
            };
        }
        String machine = "\nMachine: %s, %d cores, Java %s. Everything ran on this one machine.\n".formatted(
                System.getProperty("os.name") + " " + System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors(), Runtime.version().feature());
        Files.writeString(Path.of("docs", "results", name + ".md"), report + machine);
        System.out.println(report);
        System.exit(0);
    }

    /** Drains a full queue with 1, 2, 4 and 8 worker processes. Reports the median of three runs. */
    private String scaling() throws Exception {
        StringBuilder out = new StringBuilder("""
                # Scaling

                %d slots per worker, %d ms receiver latency. Median of 3 runs, after a warm-up.
                "Ceiling" is slots / latency: the most that many workers could do with no overhead at all.

                | Workers | Jobs per run | Jobs/sec | Ceiling | Speed-up |
                |---|---|---|---|---|
                """.formatted(SLOTS, RECEIVER_LATENCY_MS));
        double single = 0;
        try (TestReceiver receiver = new TestReceiver(0, RECEIVER_LATENCY_MS, attempt -> 200)) {
            for (int workers : new int[] {1, 2, 4, 8}) {
                for (int i = 0; i < workers; i++) {
                    launch("scale-" + workers + "-" + i, Map.of("RELAYQ_API_ENABLED", "false"));
                }
                awaitReady();
                int count = 1500 * workers;
                drain(receiver, count);
                double[] rates = new double[3];
                for (int i = 0; i < 3; i++) {
                    rates[i] = count / drain(receiver, count);
                }
                Arrays.sort(rates);
                single = workers == 1 ? rates[1] : single;
                out.append("| %d | %d | %.0f | %d | %.1fx |%n".formatted(workers, count, rates[1],
                        workers * SLOTS * 1000 / RECEIVER_LATENCY_MS, rates[1] / single));
                stopAll();
            }
        }
        return out.toString();
    }

    /** Fills the queue and returns the seconds until every job has succeeded. */
    private double drain(TestReceiver receiver, int count) throws InterruptedException {
        jdbc.execute("TRUNCATE jobs");
        enqueue(receiver.url(), count);
        long start = System.nanoTime();
        await(Duration.ofMinutes(2), () -> count("status <> 'SUCCEEDED'") == 0);
        return (System.nanoTime() - start) / 1e9;
    }

    /** Ten times over, kills one of three workers with SIGKILL while it is busy. */
    private String crash() throws Exception {
        int rounds = 10;
        int count = 3000;
        int submitted = 0;
        int delivered = 0;
        int duplicates = 0;
        int abandoned = 0;
        List<Double> recovery = new ArrayList<>();
        Map<String, String> env = Map.of("RELAYQ_API_ENABLED", "false", "RELAYQ_WORKER_LEASE", "5s");
        launch("crash-a", env);
        launch("crash-b", env);
        for (int round = 0; round < rounds; round++) {
            String victim = "crash-victim-" + round;
            Process process = launch(victim, env);
            awaitReady();
            try (TestReceiver receiver = new TestReceiver(0, RECEIVER_LATENCY_MS, attempt -> 200)) {
                jdbc.execute("TRUNCATE jobs");
                enqueue(receiver.url(), count);
                Thread.sleep(1000);
                process.destroyForcibly().waitFor();
                long killed = System.nanoTime();
                List<UUID> left = jdbc.queryForList("SELECT id FROM jobs WHERE status = 'RUNNING' AND locked_by = ?",
                        UUID.class, victim);
                await(Duration.ofMinutes(1), () -> left.stream().allMatch(id -> jdbc.queryForObject(
                        "SELECT status = 'SUCCEEDED' FROM jobs WHERE id = ?", Boolean.class, id)));
                recovery.add((System.nanoTime() - killed) / 1e9);
                await(Duration.ofMinutes(1), () -> count("status IN ('QUEUED', 'RUNNING')") == 0);
                submitted += count;
                delivered += receiver.unique();
                duplicates += receiver.total() - receiver.unique();
                abandoned += left.size();
            }
        }
        recovery.sort(null);
        return """
                # Worker crashes

                Three workers, 5 s lease, one worker killed with SIGKILL mid-run. %d rounds of %d jobs.

                | Measure | Result |
                |---|---|
                | Jobs submitted | %d |
                | Jobs delivered at least once | %d |
                | Jobs lost | %d |
                | Jobs the killed workers were running | %d |
                | Extra (duplicate) deliveries | %d |
                | Time until those jobs were finished by others | median %.1f s, worst %.1f s |

                Duplicates are expected. A worker that dies after delivering but before recording it leaves
                a job that has to be delivered again. Receivers should ignore job IDs they have already seen.
                """.formatted(rounds, count, submitted, delivered, submitted - delivered, abandoned, duplicates,
                recovery.get(rounds / 2), recovery.getLast());
    }

    /** Times claims with a large history of finished jobs, with and without the partial index. */
    private String index() {
        JobRepository jobs = new JobRepository(jdbc);
        jdbc.update("""
                INSERT INTO jobs (idempotency_key, request_hash, target_url, payload, max_attempts, status, attempts,
                                  finished_at)
                SELECT 'old-' || n, 'h', 'http://localhost/hook', '{}', 5, 'SUCCEEDED', 1, now()
                FROM generate_series(1, 1000000) n""");
        enqueue("http://localhost/hook", 10_000);
        jdbc.execute("VACUUM ANALYZE jobs");
        double[] with = timeClaims(jobs);
        jdbc.execute("DROP INDEX jobs_ready_idx");
        double[] without = timeClaims(jobs);
        return """
                # Partial index on ready jobs

                200 claims of 10 jobs each, from a table holding 1,000,000 finished and 10,000 waiting jobs.

                | | p50 | p95 |
                |---|---|---|
                | With `jobs_ready_idx` | %.2f ms | %.2f ms |
                | Without it | %.2f ms | %.2f ms |
                """.formatted(with[100], with[190], without[100], without[190]);
    }

    /** Deletes 500,000 old jobs in one statement, then in batches, while jobs are being claimed. */
    private String cleanup() throws Exception {
        return """
                # Cleaning up old jobs

                Deleting 500,000 finished jobs while another connection keeps claiming 10 jobs at a time.

                | | Total time | Longest transaction | Claim p50 | Claim p95 | Slowest claim |
                |---|---|---|---|---|---|
                %s%s""".formatted(cleanupRow("All at once", 500_000), cleanupRow("Batches of 1,000", 1_000));
    }

    private String cleanupRow(String label, int batchSize) throws Exception {
        JobRepository jobs = new JobRepository(jdbc);
        jdbc.execute("TRUNCATE jobs");
        jdbc.update("""
                INSERT INTO jobs (idempotency_key, request_hash, target_url, payload, max_attempts, status, attempts,
                                  finished_at)
                SELECT 'old-' || n, 'h', 'http://localhost/hook', '{}', 5, 'SUCCEEDED', 1, now() - interval '8 days'
                FROM generate_series(1, 500000) n""");
        enqueue("http://localhost/hook", 200_000);
        jdbc.execute("VACUUM ANALYZE jobs");
        jdbc.execute("CHECKPOINT"); // So both runs start with no pending disk writes.

        AtomicLong longest = new AtomicLong();
        AtomicLong total = new AtomicLong();
        Thread cleaner = Thread.ofPlatform().start(() -> {
            long start = System.nanoTime();
            int deleted;
            do {
                long batch = System.nanoTime();
                deleted = jobs.deleteSucceeded(Duration.ofDays(7), batchSize);
                longest.accumulateAndGet(System.nanoTime() - batch, Math::max);
            } while (deleted > 0);
            total.set(System.nanoTime() - start);
        });
        List<Double> claims = new ArrayList<>();
        while (cleaner.isAlive()) {
            long start = System.nanoTime();
            if (jobs.claim("bench", 10, Duration.ofMinutes(5)).size() != 10) {
                throw new IllegalStateException("queue ran out");
            }
            claims.add((System.nanoTime() - start) / 1e6);
        }
        if (count("status = 'SUCCEEDED'") != 0) {
            throw new IllegalStateException("cleanup did not finish");
        }
        claims.sort(null);
        return "| %s | %.1f s | %.0f ms | %.1f ms | %.1f ms | %.0f ms |%n".formatted(label, total.get() / 1e9,
                longest.get() / 1e6, claims.get(claims.size() / 2), claims.get(claims.size() * 95 / 100),
                claims.getLast());
    }

    private double[] timeClaims(JobRepository jobs) {
        double[] millis = new double[200];
        for (int i = -20; i < millis.length; i++) { // The first 20 are a warm-up.
            long start = System.nanoTime();
            if (jobs.claim("bench", 10, Duration.ofMinutes(5)).size() != 10) {
                throw new IllegalStateException("queue ran out");
            }
            if (i >= 0) {
                millis[i] = (System.nanoTime() - start) / 1e6;
            }
        }
        Arrays.sort(millis);
        return millis;
    }

    /** k6 submits jobs over HTTP at a fixed rate while four workers deliver them. */
    private String load() throws Exception {
        int rate = 500;
        String port = "18080";
        for (int i = 0; i < 4; i++) {
            launch("load-" + i, Map.of("RELAYQ_API_ENABLED", "false"));
        }
        launch("load-api", Map.of("RELAYQ_WORKER_ENABLED", "false", "RELAYQ_PORT", port));
        awaitReady();
        try (TestReceiver receiver = new TestReceiver(0, RECEIVER_LATENCY_MS, attempt -> 200)) {
            k6(port, receiver, rate, "10s"); // Warm-up
            await(Duration.ofMinutes(1), () -> count("status <> 'SUCCEEDED'") == 0);
            jdbc.execute("TRUNCATE jobs");
            String summary = k6(port, receiver, rate, "30s");
            await(Duration.ofMinutes(1), () -> count("status <> 'SUCCEEDED'") == 0);
            Map<String, Object> total = jdbc.queryForMap("""
                    SELECT count(*) AS jobs,
                           1000 * percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM finished_at - created_at)) AS p50,
                           1000 * percentile_cont(0.95) WITHIN GROUP (ORDER BY extract(epoch FROM finished_at - created_at)) AS p95
                    FROM jobs""");
            return """
                    # Live load

                    k6 submitted %d jobs/sec for 30 s while 4 workers delivered them to a receiver taking %d ms.

                    | Measure | Result |
                    |---|---|
                    | Jobs submitted and delivered | %s |
                    | Submit to delivered, p50 | %.0f ms |
                    | Submit to delivered, p95 | %.0f ms |

                    k6's own view of the submit API:

                    ```text
                    %s
                    ```
                    """.formatted(rate, RECEIVER_LATENCY_MS, total.get("jobs"), total.get("p50"), total.get("p95"),
                    summary);
        }
    }

    private String k6(String port, TestReceiver receiver, int rate, String duration) throws Exception {
        String k6 = System.getenv().getOrDefault("K6", "k6");
        Process process = new ProcessBuilder(k6, "run", "--quiet", "--no-color",
                "-e", "API=http://localhost:" + port, "-e", "API_KEY=" + API_KEY, "-e", "TARGET=" + receiver.url(),
                "-e", "RATE=" + rate, "-e", "DURATION=" + duration, "scripts/submit.k6.js")
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        if (process.waitFor() != 0) {
            throw new IllegalStateException(output);
        }
        return String.join("\n", output.lines().map(String::strip)
                .filter(l -> l.matches("(http_req_duration|http_req_failed|http_reqs|dropped_iterations|checks_succ).*"))
                .toList());
    }

    private void enqueue(String url, int count) {
        jdbc.update("""
                INSERT INTO jobs (idempotency_key, request_hash, target_url, payload, max_attempts)
                SELECT 'job-' || n, 'h', ?, '{"order": 42}', 5 FROM generate_series(1, ?) n""", url, count);
    }

    private int count(String where) {
        return jdbc.queryForObject("SELECT count(*) FROM jobs WHERE " + where, Integer.class);
    }

    /** Starts the packaged app as its own process. Call awaitReady before relying on it. */
    private Process launch(String name, Map<String, String> extra) throws Exception {
        Path logFile = LOGS.resolve(name + ".log");
        ProcessBuilder builder = new ProcessBuilder(ProcessHandle.current().info().command().orElse("java"),
                "-Xmx192m", "-jar", "target/relayq.jar").redirectErrorStream(true).redirectOutput(logFile.toFile());
        builder.environment().putAll(Map.of(
                "RELAYQ_DB_URL", postgres.getJdbcUrl("postgres", "postgres"), "RELAYQ_DB_USER", "postgres",
                "RELAYQ_API_KEY", API_KEY, "RELAYQ_WEBHOOK_SECRET", "experiment",
                "RELAYQ_WORKER_ID", name, "RELAYQ_WORKER_CONCURRENCY", String.valueOf(SLOTS),
                "RELAYQ_PORT", "0", "RELAYQ_MANAGEMENT_PORT", "0"));
        builder.environment().putAll(extra);
        Process process = builder.start();
        processes.add(process);
        starting.put(logFile, process);
        return process;
    }

    private void awaitReady() throws InterruptedException {
        await(Duration.ofMinutes(1), () -> starting.entrySet().stream().allMatch(entry -> {
            if (!entry.getValue().isAlive()) {
                throw new IllegalStateException("process exited, see " + entry.getKey());
            }
            try {
                return Files.readString(entry.getKey()).contains("Started RelayQApplication");
            } catch (IOException e) {
                return false;
            }
        }));
        starting.clear();
    }

    private static void await(Duration limit, BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + limit.toNanos();
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("timed out");
            }
            Thread.sleep(20);
        }
    }

    private void stopAll() throws InterruptedException {
        processes.forEach(Process::destroy);
        for (Process process : processes) {
            process.waitFor();
        }
        processes.clear();
    }

    @Override
    public void close() throws Exception {
        stopAll();
        postgres.close();
    }
}
