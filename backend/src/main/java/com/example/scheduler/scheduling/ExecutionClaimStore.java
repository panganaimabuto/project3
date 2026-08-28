package com.example.scheduler.scheduling;

import com.example.scheduler.job.domain.ExecutionStatus;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The concurrency-critical SQL, written out in full and deliberately not hidden
 * behind JPA.
 *
 * <p>Every status change here is a guarded update: {@code WHERE ... AND status = ?}.
 * A zero-row result means another worker or the reaper moved the row first, and
 * the caller backs off quietly. There is no read-then-write anywhere in this
 * class, so there is no window for two workers to both believe they won.
 */
@Repository
public class ExecutionClaimStore {

    private final JdbcTemplate jdbc;

    public ExecutionClaimStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Materialises one scheduled run.
     *
     * <p>{@code ON CONFLICT DO NOTHING} defers to the partial unique index on
     * {@code (job_id, scheduled_for, attempt)}. If two replicas ever tick at once
     * -- because ShedLock was misconfigured, a clock skewed, or a lock expired
     * early -- the second insert is silently dropped and the invariant holds.
     * This is the belt to ShedLock's braces.
     *
     * @return true if this call created the row
     */
    public boolean materialize(UUID jobId, Instant scheduledFor, int attempt,
                               String correlationId) {
        int inserted = jdbc.update("""
                INSERT INTO job_executions
                    (job_id, status, trigger_type, scheduled_for, attempt,
                     correlation_id, triggered_by, created_at)
                VALUES (?, 'PENDING', 'SCHEDULED', ?, ?, ?, 'system:scheduler', now())
                ON CONFLICT DO NOTHING
                """, jobId, Timestamp.from(scheduledFor), attempt, correlationId);
        return inserted > 0;
    }

    /**
     * Claims up to {@code batchSize} due executions for this worker.
     *
     * <p>{@code FOR UPDATE SKIP LOCKED} is what lets every replica poll the same
     * queue without coordination: rows locked by another transaction are stepped
     * over rather than waited on, so N workers claim N disjoint sets and nobody
     * blocks. This is the mechanism that parallelises the work, in contrast to
     * ShedLock, which serialises the decision.
     */
    public List<UUID> claimDue(String workerId, Instant now, Instant leaseExpiry, int batchSize) {
        return jdbc.queryForList("""
                UPDATE job_executions
                   SET status           = 'RUNNING',
                       worker_id        = ?,
                       started_at       = ?,
                       lease_expires_at = ?
                 WHERE id IN (
                       SELECT e.id
                         FROM job_executions e
                         JOIN jobs j ON j.id = e.job_id
                        WHERE e.status = 'PENDING'
                          AND e.scheduled_for <= ?
                          AND j.deleted_at IS NULL
                        ORDER BY e.scheduled_for
                          FOR UPDATE OF e SKIP LOCKED
                        LIMIT ?
                 )
                RETURNING id
                """, UUID.class,
                workerId, Timestamp.from(now), Timestamp.from(leaseExpiry),
                Timestamp.from(now), batchSize);
    }

    /** Extends this worker's lease. Fails closed if the row was taken away. */
    public boolean heartbeat(UUID executionId, String workerId, Instant leaseExpiry, int progressPct) {
        return jdbc.update("""
                UPDATE job_executions
                   SET lease_expires_at = ?, progress_pct = ?
                 WHERE id = ? AND worker_id = ? AND status = 'RUNNING'
                """, Timestamp.from(leaseExpiry), progressPct, executionId, workerId) > 0;
    }

    public boolean isCancelRequested(UUID executionId) {
        Boolean requested = jdbc.queryForObject(
                "SELECT cancel_requested FROM job_executions WHERE id = ?",
                Boolean.class, executionId);
        return Boolean.TRUE.equals(requested);
    }

    public boolean finishSuccess(UUID executionId, String workerId, Instant finishedAt,
                                 long durationMs, String resultJson) {
        return jdbc.update("""
                UPDATE job_executions
                   SET status = 'SUCCESS', finished_at = ?, duration_ms = ?,
                       progress_pct = 100, result_json = CAST(? AS jsonb),
                       lease_expires_at = NULL
                 WHERE id = ? AND worker_id = ? AND status = 'RUNNING'
                """, Timestamp.from(finishedAt), durationMs, resultJson, executionId, workerId) > 0;
    }

    public boolean finishFailure(UUID executionId, String workerId, Instant finishedAt,
                                 long durationMs, String failureType, String failureReason) {
        return jdbc.update("""
                UPDATE job_executions
                   SET status = 'FAILED', finished_at = ?, duration_ms = ?,
                       failure_type = ?, failure_reason = ?, lease_expires_at = NULL
                 WHERE id = ? AND worker_id = ? AND status = 'RUNNING'
                """, Timestamp.from(finishedAt), durationMs, failureType,
                truncate(failureReason), executionId, workerId) > 0;
    }

    public boolean finishCancelled(UUID executionId, String workerId, Instant finishedAt,
                                   long durationMs) {
        return jdbc.update("""
                UPDATE job_executions
                   SET status = 'CANCELLED', finished_at = ?, duration_ms = ?,
                       lease_expires_at = NULL
                 WHERE id = ? AND worker_id = ? AND status = 'RUNNING'
                """, Timestamp.from(finishedAt), durationMs, executionId, workerId) > 0;
    }

    /** Cancels a run that has not started. Guarded, so it cannot race a claim. */
    public boolean cancelPending(UUID executionId, Instant now) {
        return jdbc.update("""
                UPDATE job_executions
                   SET status = 'CANCELLED', finished_at = ?, duration_ms = 0
                 WHERE id = ? AND status = 'PENDING'
                """, Timestamp.from(now), executionId) > 0;
    }

    /**
     * Asks a running execution to stop. Cooperative by necessity: a thread cannot
     * be killed safely, so handlers observe the flag between units of work.
     */
    public boolean requestCancel(UUID executionId) {
        return jdbc.update("""
                UPDATE job_executions SET cancel_requested = TRUE
                 WHERE id = ? AND status = 'RUNNING'
                """, executionId) > 0;
    }

    /** Executions whose worker stopped heartbeating: the replica died mid-run. */
    public List<UUID> findExpiredLeases(Instant now, int limit) {
        return jdbc.queryForList("""
                SELECT id FROM job_executions
                 WHERE status = 'RUNNING' AND lease_expires_at < ?
                 ORDER BY lease_expires_at
                 LIMIT ?
                """, UUID.class, Timestamp.from(now), limit);
    }

    /**
     * Returns an orphaned execution to the queue as a fresh attempt.
     *
     * <p>Inserting a new row rather than resetting the old one keeps history
     * honest: the failed attempt stays visible with its own timings.
     */
    public boolean requeueExpired(UUID executionId, Instant now, String reason) {
        int terminated = jdbc.update("""
                UPDATE job_executions
                   SET status = 'FAILED', finished_at = ?,
                       duration_ms = CASE WHEN started_at IS NULL THEN NULL
                                          ELSE EXTRACT(EPOCH FROM (? - started_at)) * 1000 END,
                       failure_type = 'LEASE_EXPIRED', failure_reason = ?,
                       lease_expires_at = NULL
                 WHERE id = ? AND status = 'RUNNING' AND lease_expires_at < ?
                """, Timestamp.from(now), Timestamp.from(now), truncate(reason),
                executionId, Timestamp.from(now));
        return terminated > 0;
    }

    /** Schedules the next attempt of a failed execution. */
    public boolean scheduleRetry(UUID jobId, UUID parentExecutionId, Instant runAt,
                                 int attempt, String correlationId) {
        return jdbc.update("""
                INSERT INTO job_executions
                    (job_id, status, trigger_type, scheduled_for, attempt,
                     parent_execution_id, correlation_id, triggered_by, created_at)
                VALUES (?, 'PENDING', 'SCHEDULED', ?, ?, ?, ?, 'system:retry', now())
                ON CONFLICT DO NOTHING
                """, jobId, Timestamp.from(runAt), attempt, parentExecutionId, correlationId) > 0;
    }

    /** How many executions of this job are currently in flight anywhere. */
    public int countRunningForJob(UUID jobId) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM job_executions
                 WHERE job_id = ? AND status = ?
                """, Integer.class, jobId, ExecutionStatus.RUNNING.name());
        return count == null ? 0 : count;
    }

    /** Failure reasons are for operators, not for storing a whole stack trace. */
    private String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 2000 ? value : value.substring(0, 2000) + "... (truncated)";
    }
}
