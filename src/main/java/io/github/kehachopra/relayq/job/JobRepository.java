package io.github.kehachopra.relayq.job;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** All job state changes happen here, each as a single SQL statement, so each one is atomic. */
@Repository
public class JobRepository {
    private final JdbcTemplate jdbc;

    public JobRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts the job, or returns empty if the idempotency key is already taken. */
    public Optional<Job> insertIfAbsent(String key, String hash, String targetUrl, String payload,
                                        int maxAttempts, int delaySeconds) {
        return jdbc.query("""
                INSERT INTO jobs (idempotency_key, request_hash, target_url, payload, max_attempts, run_at)
                VALUES (?, ?, ?, ?::jsonb, ?, now() + ? * interval '1 second')
                ON CONFLICT (idempotency_key) DO NOTHING
                RETURNING *
                """, JobRepository::map, key, hash, targetUrl, payload, maxAttempts, delaySeconds)
                .stream().findFirst();
    }

    public Optional<Job> findByKey(String key) {
        return jdbc.query("SELECT * FROM jobs WHERE idempotency_key = ?", JobRepository::map, key)
                .stream().findFirst();
    }

    public Optional<Job> findById(UUID id) {
        return jdbc.query("SELECT * FROM jobs WHERE id = ?", JobRepository::map, id).stream().findFirst();
    }

    public List<Job> findByStatus(JobStatus status, int limit) {
        return jdbc.query("SELECT * FROM jobs WHERE status = ? ORDER BY created_at DESC LIMIT ?",
                JobRepository::map, status.name(), limit);
    }

    /**
     * Claims up to {@code limit} ready jobs. SKIP LOCKED makes workers step over rows another worker
     * is claiming right now, so they neither wait for each other nor receive the same job.
     */
    public List<Job> claim(String workerId, int limit) {
        return jdbc.query("""
                WITH ready AS (
                    SELECT id FROM jobs
                    WHERE status = 'QUEUED' AND run_at <= now()
                    ORDER BY run_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE jobs SET status = 'RUNNING', locked_by = ?, attempts = attempts + 1
                FROM ready WHERE jobs.id = ready.id
                RETURNING jobs.*
                """, JobRepository::map, limit, workerId);
    }

    public boolean markSucceeded(Job job) {
        return jdbc.update("""
                UPDATE jobs SET status = 'SUCCEEDED', finished_at = now(), locked_by = NULL, last_error = NULL
                WHERE id = ? AND status = 'RUNNING' AND locked_by = ?
                """, job.id(), job.lockedBy()) == 1;
    }

    public boolean markDead(Job job, String error) {
        return jdbc.update("""
                UPDATE jobs SET status = 'DEAD', finished_at = now(), locked_by = NULL, last_error = ?
                WHERE id = ? AND status = 'RUNNING' AND locked_by = ?
                """, error, job.id(), job.lockedBy()) == 1;
    }

    /** Puts a failed job back in the queue, to run again after the delay. */
    public boolean scheduleRetry(Job job, Duration delay, String error) {
        return jdbc.update("""
                UPDATE jobs SET status = 'QUEUED', run_at = now() + ? * interval '1 millisecond',
                                locked_by = NULL, last_error = ?
                WHERE id = ? AND status = 'RUNNING' AND locked_by = ?
                """, delay.toMillis(), error, job.id(), job.lockedBy()) == 1;
    }

    /** Gives a dead job a fresh set of attempts. Returns empty if the job is not dead. */
    public Optional<Job> requeueDead(UUID id) {
        return jdbc.query("""
                UPDATE jobs SET status = 'QUEUED', attempts = 0, run_at = now(), finished_at = NULL
                WHERE id = ? AND status = 'DEAD'
                RETURNING *
                """, JobRepository::map, id).stream().findFirst();
    }

    private static Job map(ResultSet rs, int row) throws SQLException {
        return new Job(rs.getObject("id", UUID.class), rs.getString("idempotency_key"),
                rs.getString("request_hash"), rs.getString("target_url"), rs.getString("payload"),
                JobStatus.valueOf(rs.getString("status")), rs.getInt("attempts"), rs.getInt("max_attempts"),
                instant(rs, "run_at"), rs.getString("locked_by"), rs.getString("last_error"),
                instant(rs, "created_at"), instant(rs, "finished_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
