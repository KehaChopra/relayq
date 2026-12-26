package io.github.kehachopra.relayq.job;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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

    /** Counts of unfinished and dead jobs, and how long the oldest ready job has waited. */
    public record QueueStats(long queued, long running, long dead, double lagSeconds) {
    }

    /** Each part reads a partial index, so finished jobs do not slow it down. */
    public QueueStats stats() {
        return jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM jobs WHERE status = 'QUEUED') AS queued,
                       (SELECT count(*) FROM jobs WHERE status = 'RUNNING') AS running,
                       (SELECT count(*) FROM jobs WHERE status = 'DEAD') AS dead,
                       (SELECT coalesce(greatest(extract(epoch FROM now() - min(run_at)), 0), 0)
                        FROM jobs WHERE status = 'QUEUED') AS lag
                """, (rs, row) -> new QueueStats(rs.getLong("queued"), rs.getLong("running"),
                rs.getLong("dead"), rs.getDouble("lag")));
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
    public List<Job> claim(String workerId, int limit, Duration lease) {
        return jdbc.query("""
                WITH ready AS (
                    SELECT id FROM jobs
                    WHERE status = 'QUEUED' AND run_at <= now()
                    ORDER BY run_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE jobs SET status = 'RUNNING', locked_by = ?, attempts = attempts + 1,
                                lease_token = lease_token + 1,
                                lease_until = now() + ? * interval '1 millisecond'
                FROM ready WHERE jobs.id = ready.id
                RETURNING jobs.*
                """, JobRepository::map, limit, workerId, lease.toMillis());
    }

    /** Extends the lease on these jobs. Returns the ones this worker still holds. */
    public Set<Lease> renew(Collection<Lease> leases, Duration lease) {
        return new HashSet<>(jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    UPDATE jobs SET lease_until = now() + ? * interval '1 millisecond'
                    FROM unnest(?, ?) AS held (id, token)
                    WHERE jobs.id = held.id AND jobs.lease_token = held.token AND jobs.status = 'RUNNING'
                    RETURNING jobs.id, jobs.lease_token
                    """);
            statement.setLong(1, lease.toMillis());
            statement.setArray(2, connection.createArrayOf("uuid",
                    leases.stream().map(Lease::jobId).toArray()));
            statement.setArray(3, connection.createArrayOf("bigint",
                    leases.stream().map(Lease::token).toArray()));
            return statement;
        }, (rs, row) -> new Lease(rs.getObject("id", UUID.class), rs.getLong("lease_token"))));
    }

    /**
     * Takes jobs back from workers that stopped renewing. A job with attempts left is queued again;
     * otherwise it is dead, so a job that keeps crashing its worker cannot run forever.
     */
    public int recoverExpired(int limit) {
        return jdbc.update("""
                WITH expired AS (
                    SELECT id FROM jobs
                    WHERE status = 'RUNNING' AND lease_until < now()
                    ORDER BY lease_until
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE jobs SET status = CASE WHEN attempts < max_attempts THEN 'QUEUED' ELSE 'DEAD' END,
                                finished_at = CASE WHEN attempts < max_attempts THEN NULL ELSE now() END,
                                run_at = now(), locked_by = NULL,
                                last_error = 'lease expired: worker ' || locked_by || ' stopped responding'
                FROM expired WHERE jobs.id = expired.id
                """, limit);
    }

    /** Deletes up to {@code limit} succeeded jobs that finished longer ago than {@code keep}. */
    public int deleteSucceeded(Duration keep, int limit) {
        return jdbc.update("""
                WITH old AS (
                    SELECT id FROM jobs
                    WHERE status = 'SUCCEEDED' AND finished_at < now() - ? * interval '1 millisecond'
                    ORDER BY finished_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                DELETE FROM jobs USING old WHERE jobs.id = old.id
                """, keep.toMillis(), limit);
    }

    // The three methods below return false, and change nothing, if the job was claimed again since.

    public boolean markSucceeded(Job job) {
        return jdbc.update("""
                UPDATE jobs SET status = 'SUCCEEDED', finished_at = now(), locked_by = NULL, last_error = NULL
                WHERE id = ? AND status = 'RUNNING' AND lease_token = ?
                """, job.id(), job.leaseToken()) == 1;
    }

    public boolean markDead(Job job, String error) {
        return jdbc.update("""
                UPDATE jobs SET status = 'DEAD', finished_at = now(), locked_by = NULL, last_error = ?
                WHERE id = ? AND status = 'RUNNING' AND lease_token = ?
                """, error, job.id(), job.leaseToken()) == 1;
    }

    /** Puts a failed job back in the queue, to run again after the delay. */
    public boolean scheduleRetry(Job job, Duration delay, String error) {
        return jdbc.update("""
                UPDATE jobs SET status = 'QUEUED', run_at = now() + ? * interval '1 millisecond',
                                locked_by = NULL, last_error = ?
                WHERE id = ? AND status = 'RUNNING' AND lease_token = ?
                """, delay.toMillis(), error, job.id(), job.leaseToken()) == 1;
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
                instant(rs, "run_at"), rs.getString("locked_by"), rs.getLong("lease_token"),
                rs.getString("last_error"),
                instant(rs, "created_at"), instant(rs, "finished_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
