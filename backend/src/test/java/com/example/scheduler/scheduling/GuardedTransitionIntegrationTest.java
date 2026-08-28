package com.example.scheduler.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.scheduler.AbstractIntegrationTest;
import com.example.scheduler.job.domain.ExecutionStatus;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobExecution;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.job.domain.ScheduleType;
import com.example.scheduler.job.infra.JobExecutionRepository;
import com.example.scheduler.job.infra.JobRepository;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Every status change in {@link ExecutionClaimStore} is a guarded update --
 * {@code UPDATE ... WHERE id = ? AND status = ?} (and, where ownership matters,
 * {@code AND worker_id = ?}). ARCHITECTURE.md §4.3: "Transitions are guarded in SQL,
 * not in Java. A zero-row update means someone else moved it, and the worker abandons
 * quietly. No read-then-write races."
 *
 * <p>That sentence is the whole reason this scheduler needs no distributed lock around
 * execution. It is only true if the guards actually hold, so this class attacks them:
 * it applies each transition twice, applies it from the wrong worker, applies it from
 * the wrong state, and races two callers into the same one.
 *
 * <p>What a regression costs in production, concretely: a read-then-write here would
 * let a worker resurrected after a GC pause write SUCCESS over an execution the reaper
 * had already failed and another replica had already re-run -- the operator would see a
 * green row for a run that failed, with the timings of a worker that no longer owned it.
 * These are the transitions that make "at-least-once, never silently double-applied"
 * true.
 */
@DisplayName("Guarded transitions: a status change cannot double-apply or be applied by a stranger")
class GuardedTransitionIntegrationTest extends AbstractIntegrationTest {

    private static final String OWNER = "replica-owner";
    private static final String STRANGER = "replica-stranger";

    @Autowired
    private ExecutionClaimStore claims;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private JobExecutionRepository executions;

    @Autowired
    private JdbcTemplate jdbc;

    private UUID jobId;
    private Instant now;
    private Instant leaseExpiry;
    private final AtomicInteger rowCounter = new AtomicInteger();

    @BeforeEach
    void createTheJobUnderTest() {
        Job job = new Job("test:" + getClass().getSimpleName(), Instant.now());
        job.setName("guarded-transition-" + UUID.randomUUID());
        job.setJobType(JobType.DELAYED_TASK);
        job.setPayload(java.util.Map.<String, Object>of("durationSeconds", 1, "steps", 1));
        job.setScheduleType(ScheduleType.ONE_OFF);
        job.setRunAt(Instant.now().plus(Duration.ofDays(1)));
        // Soft-deleted, so nothing else polling this shared context can claim or
        // reap the rows these tests set up.
        job.softDelete(Instant.now());
        jobId = jobs.save(job).getId();

        now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        // Rows here are dated well into the future, which keeps them out of the way
        // of any wall-clock claim or reap query running elsewhere.
        leaseExpiry = now.plus(Duration.ofHours(6));
    }

    @AfterEach
    void parkTheTestData() {
        jdbc.update("""
                UPDATE job_executions SET status = 'CANCELLED', lease_expires_at = NULL
                 WHERE job_id = ? AND status IN ('PENDING','RUNNING')
                """, jobId);
        jdbc.update("UPDATE jobs SET deleted_at = now() WHERE id = ?", jobId);
    }

    @Nested
    @DisplayName("Finishing a run")
    class Finishing {

        /**
         * Terminality is one-way. The first completion wins and every later one is
         * refused, so a duplicated completion -- a retried HTTP call, a worker that
         * woke from a pause, a bug that calls the handler's callback twice -- cannot
         * rewrite finished_at, duration_ms or result_json after the fact.
         */
        @Test
        @DisplayName("finishSuccess applies once and is refused the second time")
        void finishSuccessIsNotIdempotentlyReappliedOverATerminalRow() {
            UUID id = insertRunning(OWNER);

            assertThat(claims.finishSuccess(id, OWNER, now, 1_234L, "{\"rows\":7}"))
                    .describedAs("the first completion is the real one")
                    .isTrue();
            assertThat(claims.finishSuccess(id, OWNER, now.plusSeconds(60), 99_999L, "{\"rows\":0}"))
                    .describedAs("SUCCESS is terminal; a second completion must be refused")
                    .isFalse();

            JobExecution row = executions.findById(id).orElseThrow();
            assertThat(row.getStatus()).isEqualTo(ExecutionStatus.SUCCESS);
            assertThat(row.getFinishedAt())
                    .describedAs("the second call must not have rewritten history")
                    .isEqualTo(now);
            assertThat(row.getDurationMs()).isEqualTo(1_234L);
            assertThat(row.getProgressPct()).isEqualTo(100);
            assertThat(row.getResultJson()).containsEntry("rows", 7);
            assertThat(row.getLeaseExpiresAt())
                    .describedAs("a finished run must release its lease")
                    .isNull();
        }

        /**
         * Ownership is part of the guard, not an assumption. After a lease expires and
         * the reaper reclaims a row, the original worker may still be alive and may
         * still finish its work -- it must not be able to report on a row it no longer
         * owns. Regression = a zombie worker silently overwrites the outcome of the
         * replica that legitimately re-ran the job.
         */
        @Test
        @DisplayName("finishSuccess from a worker that does not own the row is refused")
        void finishSuccessRequiresOwnership() {
            UUID id = insertRunning(OWNER);

            assertThat(claims.finishSuccess(id, STRANGER, now, 10L, "{\"stolen\":true}"))
                    .describedAs("worker_id is in the WHERE clause for exactly this reason")
                    .isFalse();

            JobExecution row = executions.findById(id).orElseThrow();
            assertThat(row.getStatus()).isEqualTo(ExecutionStatus.RUNNING);
            assertThat(row.getWorkerId()).isEqualTo(OWNER);
            assertThat(row.getFinishedAt()).isNull();
            assertThat(row.getResultJson()).isNull();
        }

        /**
         * The same guard on the failure path. Success and failure are symmetric
         * writers to the same row, so whichever lands first must exclude the other:
         * a late failure report must never turn a completed run red.
         */
        @Test
        @DisplayName("finishFailure cannot overwrite an execution that already succeeded")
        void aTerminalRowRejectsTheOppositeOutcome() {
            UUID id = insertRunning(OWNER);
            assertThat(claims.finishSuccess(id, OWNER, now, 500L, "{\"rows\":1}")).isTrue();

            assertThat(claims.finishFailure(id, OWNER, now.plusSeconds(5), 5_000L,
                    "HANDLER_ERROR", "arrived too late"))
                    .isFalse();

            JobExecution row = executions.findById(id).orElseThrow();
            assertThat(row.getStatus()).isEqualTo(ExecutionStatus.SUCCESS);
            assertThat(row.getFailureType()).isNull();
        }
    }

    @Nested
    @DisplayName("Cancelling a run")
    class Cancelling {

        /**
         * The state boundary from §4.5: PENDING can be cancelled outright, RUNNING
         * cannot -- a thread cannot be killed safely, so a running job is asked to
         * stop (cancel_requested) and cooperates. If cancelPending were not guarded on
         * status, an operator's cancel could race a worker's claim and mark a row
         * CANCELLED while its handler was already executing: the console would show a
         * cancelled job that in fact ran to completion.
         */
        @Test
        @DisplayName("cancelPending succeeds on PENDING and is refused on RUNNING")
        void onlyWorkThatHasNotStartedCanBeCancelledOutright() {
            UUID pending = insertPending();
            UUID running = insertRunning(OWNER);

            assertThat(claims.cancelPending(pending, now))
                    .describedAs("work that has not started can simply be dropped")
                    .isTrue();
            assertThat(claims.cancelPending(running, now))
                    .describedAs("a claimed row is the worker's; cancellation must be cooperative")
                    .isFalse();

            JobExecution cancelled = executions.findById(pending).orElseThrow();
            assertThat(cancelled.getStatus()).isEqualTo(ExecutionStatus.CANCELLED);
            assertThat(cancelled.getFinishedAt()).isEqualTo(now);
            assertThat(cancelled.getDurationMs()).isZero();

            JobExecution untouched = executions.findById(running).orElseThrow();
            assertThat(untouched.getStatus()).isEqualTo(ExecutionStatus.RUNNING);
            assertThat(untouched.getFinishedAt()).isNull();

            // ...and cancellation is itself terminal.
            assertThat(claims.cancelPending(pending, now.plusSeconds(1))).isFalse();
        }

        /**
         * The realistic operator race: two admins (or one impatient admin and a
         * retrying browser) cancelling the same queued run at the same instant. Under
         * READ COMMITTED the second UPDATE blocks on the first, then re-evaluates its
         * guard against the committed row and matches nothing -- which is precisely
         * why the guard must live in the WHERE clause and not in a Java if-statement.
         *
         * <p>Exactly one caller may be told "cancelled", because the API turns that
         * boolean into 204 vs 409 for the operator.
         */
        @Test
        @DisplayName("two operators cancelling the same pending run: exactly one wins")
        void concurrentCancelsHaveExactlyOneWinner() throws Exception {
            UUID pending = insertPending();

            List<Boolean> results = race(2, () -> claims.cancelPending(pending, now));

            assertThat(results).containsExactlyInAnyOrder(true, false);
            assertThat(executions.findById(pending).orElseThrow().getStatus())
                    .isEqualTo(ExecutionStatus.CANCELLED);
        }

        /**
         * Eight callers is the same invariant with no room for luck: whatever the
         * interleaving, the number of callers that believe they cancelled the run is
         * one.
         */
        @Test
        @DisplayName("eight callers cancelling the same pending run: still exactly one wins")
        void concurrentCancelsNeverDoubleApply() throws Exception {
            UUID pending = insertPending();

            List<Boolean> results = race(8, () -> claims.cancelPending(pending, now));

            assertThat(results.stream().filter(Boolean::booleanValue).count()).isEqualTo(1);
            assertThat(countByStatus("CANCELLED")).isEqualTo(1);
        }

        /**
         * requestCancel is the RUNNING-side counterpart: it only sets a flag, and only
         * on a row that is actually running. Setting it on queued or finished work
         * would leave a flag nobody will ever read.
         */
        @Test
        @DisplayName("requestCancel only marks work that is actually running")
        void cooperativeCancellationAppliesOnlyToRunningWork() {
            UUID running = insertRunning(OWNER);
            UUID pending = insertPending();

            assertThat(claims.requestCancel(running)).isTrue();
            assertThat(claims.isCancelRequested(running)).isTrue();

            assertThat(claims.requestCancel(pending))
                    .describedAs("queued work is cancelled outright, not asked politely")
                    .isFalse();
            assertThat(claims.isCancelRequested(pending)).isFalse();
        }
    }

    // --- helpers ------------------------------------------------------------

    /** Queued work: no owner, no lease, nothing started. */
    private UUID insertPending() {
        return jdbc.queryForObject("""
                INSERT INTO job_executions
                    (job_id, status, trigger_type, scheduled_for, attempt, triggered_by, created_at)
                VALUES (?, 'PENDING', 'SCHEDULED', ?, 0, 'test:seed', now())
                RETURNING id
                """, UUID.class, jobId, Timestamp.from(nextWindow()));
    }

    /** Claimed work: exactly what {@code claimDue} leaves behind. */
    private UUID insertRunning(String workerId) {
        return jdbc.queryForObject("""
                INSERT INTO job_executions
                    (job_id, status, trigger_type, scheduled_for, attempt, worker_id,
                     started_at, lease_expires_at, triggered_by, created_at)
                VALUES (?, 'RUNNING', 'SCHEDULED', ?, 0, ?, ?, ?, 'test:seed', now())
                RETURNING id
                """, UUID.class, jobId, Timestamp.from(nextWindow()), workerId,
                Timestamp.from(now), Timestamp.from(leaseExpiry));
    }

    /** Distinct scheduled_for per row, so uq_exec_scheduled is never the thing failing. */
    private Instant nextWindow() {
        return now.plus(Duration.ofDays(1)).plusSeconds(rowCounter.incrementAndGet());
    }

    private int countByStatus(String status) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM job_executions WHERE job_id = ? AND status = ?",
                Integer.class, jobId, status);
        return count == null ? 0 : count;
    }

    private <T> List<T> race(int threads, Callable<T> action) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(20, TimeUnit.SECONDS);
                    return action.call();
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
