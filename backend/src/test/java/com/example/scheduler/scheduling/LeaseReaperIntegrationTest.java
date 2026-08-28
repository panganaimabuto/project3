package com.example.scheduler.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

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
 * Crash recovery: what happens to work in flight when a replica is {@code kill -9}'d
 * (§4.4, "the case nobody handles").
 *
 * <p>A claimed execution is RUNNING and owned by a worker that no longer exists. No
 * exception was thrown, no shutdown hook ran, nothing rolled back -- the row simply
 * stops changing. The only thing that can distinguish "still working" from "dead" is
 * the lease: a claim is valid until {@code lease_expires_at}, and a live worker keeps
 * pushing that instant forward with {@link ExecutionClaimStore#heartbeat}. When it
 * stops, the row becomes reclaimable.
 *
 * <p>Without this, a single {@code kill -9} strands an execution in RUNNING forever:
 * the console shows a job that never finishes, the per-job concurrency limit is
 * permanently consumed, and the next scheduled run of that job may never start.
 *
 * <p>Time is simulated with instants rather than by sleeping: every method under test
 * takes "now" as a parameter, so the tests move the clock instead of waiting for it.
 * The lease instants are also chosen so that no reaper running on real wall-clock time
 * would consider these rows expired -- the rows are only expired relative to this
 * test's simulated clock.
 */
@DisplayName("Lease reaper: a kill -9'd replica cannot strand work in RUNNING")
class LeaseReaperIntegrationTest extends AbstractIntegrationTest {

    private static final int REAPER_LIMIT = 1_000;

    @Autowired
    private ExecutionClaimStore claims;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private JobExecutionRepository executions;

    @Autowired
    private JdbcTemplate jdbc;

    private UUID jobId;
    private final AtomicInteger rowCounter = new AtomicInteger();

    /** When the work started. */
    private Instant startedAt;
    /** A lease that has run out as of {@link #reaperNow}, but not in real time. */
    private Instant expiredLease;
    /** A lease that is still live as of {@link #reaperNow}. */
    private Instant validLease;
    /** The reaper's simulated "now". */
    private Instant reaperNow;

    @BeforeEach
    void createTheJobUnderTest() {
        Job job = new Job("test:" + getClass().getSimpleName(), Instant.now());
        job.setName("lease-reaper-" + UUID.randomUUID());
        job.setJobType(JobType.DELAYED_TASK);
        job.setPayload(java.util.Map.<String, Object>of("durationSeconds", 1, "steps", 1));
        job.setScheduleType(ScheduleType.ONE_OFF);
        job.setRunAt(Instant.now().plus(Duration.ofDays(1)));
        job.softDelete(Instant.now());
        jobId = jobs.save(job).getId();

        Instant realNow = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        startedAt = realNow;
        expiredLease = realNow.plus(Duration.ofHours(1));
        reaperNow = realNow.plus(Duration.ofHours(2));
        validLease = realNow.plus(Duration.ofHours(3));
    }

    @AfterEach
    void parkTheTestData() {
        // Leave nothing RUNNING behind: a stray leased row is exactly what other
        // tests in this shared context should not have to reason about.
        jdbc.update("""
                UPDATE job_executions SET status = 'CANCELLED', lease_expires_at = NULL
                 WHERE job_id = ? AND status IN ('PENDING','RUNNING')
                """, jobId);
        jdbc.update("UPDATE jobs SET deleted_at = now() WHERE id = ?", jobId);
    }

    @Nested
    @DisplayName("Reclaiming orphaned work")
    class ExpiredLeases {

        /**
         * The kill -9 recovery path end to end.
         *
         * <p>Invariant: a RUNNING execution whose lease has run out is discoverable
         * and can be moved to a terminal state with an honest cause and honest
         * timings. Regression = orphaned executions accumulate silently and the
         * scheduler slowly stops running the jobs they belong to.
         */
        @Test
        @DisplayName("an expired lease is found and terminated as FAILED/LEASE_EXPIRED with a duration")
        void anOrphanedExecutionIsFoundAndReaped() {
            UUID orphan = insertRunning("dead-replica-1", expiredLease);

            assertThat(claims.findExpiredLeases(reaperNow, REAPER_LIMIT))
                    .describedAs("the reaper must be able to see work its worker abandoned")
                    .contains(orphan);

            assertThat(claims.requeueExpired(orphan, reaperNow, "worker lease expired")).isTrue();

            JobExecution row = executions.findById(orphan).orElseThrow();
            assertThat(row.getStatus()).isEqualTo(ExecutionStatus.FAILED);
            assertThat(row.getFailureType())
                    .describedAs("operators must be able to tell a crash from a handler error")
                    .isEqualTo("LEASE_EXPIRED");
            assertThat(row.getFailureReason()).isEqualTo("worker lease expired");
            assertThat(row.getFinishedAt()).isEqualTo(reaperNow);
            assertThat(row.getDurationMs())
                    .describedAs("R3 requires a duration on every finished execution")
                    .isNotNull()
                    .isCloseTo(Duration.between(startedAt, reaperNow).toMillis(), within(1L));
            assertThat(row.getLeaseExpiresAt())
                    .describedAs("a terminal row must not keep a lease the reaper would revisit")
                    .isNull();

            assertThat(claims.findExpiredLeases(reaperNow, REAPER_LIMIT)).doesNotContain(orphan);
        }

        /**
         * The other half of the guarantee, and the more dangerous direction: a worker
         * that is alive and heartbeating must never have its work taken away.
         *
         * <p>If a live lease were reaped, the design would create the very duplicate
         * execution it exists to prevent -- the original handler would still be
         * running while a second replica picked the work up.
         */
        @Test
        @DisplayName("a RUNNING execution with a valid lease is left alone")
        void aLiveWorkerIsNeverReaped() {
            UUID healthy = insertRunning("live-replica", validLease);

            assertThat(claims.findExpiredLeases(reaperNow, REAPER_LIMIT))
                    .describedAs("a lease that has not run out is not evidence of a crash")
                    .doesNotContain(healthy);

            assertThat(claims.requeueExpired(healthy, reaperNow, "should not happen"))
                    .describedAs("requeue is guarded on lease_expires_at, not just on status")
                    .isFalse();

            JobExecution row = executions.findById(healthy).orElseThrow();
            assertThat(row.getStatus()).isEqualTo(ExecutionStatus.RUNNING);
            assertThat(row.getLeaseExpiresAt()).isEqualTo(validLease);
            assertThat(row.getFailureType()).isNull();
        }

        /**
         * The reaper itself runs on every replica. Its guard
         * ({@code WHERE status = 'RUNNING' AND lease_expires_at < ?}) has to make a
         * second reap a no-op, or a slow reaper could overwrite the timings written
         * by the one that got there first.
         */
        @Test
        @DisplayName("two reapers racing the same orphan: exactly one terminates it")
        void twoReapersCannotBothTerminateTheSameRow() throws Exception {
            UUID orphan = insertRunning("dead-replica-2", expiredLease);

            List<Boolean> results = race(4, () ->
                    claims.requeueExpired(orphan, reaperNow, "worker lease expired"));

            assertThat(results.stream().filter(Boolean::booleanValue).count())
                    .describedAs("a terminal row must not be re-terminated")
                    .isEqualTo(1);
            assertThat(executions.findById(orphan).orElseThrow().getStatus())
                    .isEqualTo(ExecutionStatus.FAILED);
        }

        /**
         * Documents what the claim store actually does today, so nobody has to infer
         * it from a method name.
         *
         * <p>{@code requeueExpired} <em>terminates</em>; it does not insert an
         * attempt+1 row, so re-queueing an orphan for another try is the caller's
         * job, not this method's. Worth knowing before wiring a reaper: if the
         * caller does not schedule the retry, a crash mid-run means the run is lost,
         * not retried.
         */
        @Test
        @DisplayName("requeueExpired terminates the orphan; it does not itself create attempt+1")
        void requeueExpiredDoesNotCreateTheNextAttemptItself() {
            UUID orphan = insertRunning("dead-replica-3", expiredLease);
            int before = countRowsForJob();

            assertThat(claims.requeueExpired(orphan, reaperNow, "worker lease expired")).isTrue();

            assertThat(countRowsForJob())
                    .describedAs("no new attempt row is inserted by requeueExpired")
                    .isEqualTo(before);
        }
    }

    @Nested
    @DisplayName("Heartbeats")
    class Heartbeats {

        /**
         * The heartbeat is what keeps a long-running job from being declared dead by
         * its own scheduler. If it stopped extending the lease, every job running for
         * longer than one lease period would be reaped and re-run mid-flight.
         */
        @Test
        @DisplayName("the owning worker extends its own lease")
        void heartbeatExtendsTheLeaseForTheOwner() {
            UUID mine = insertRunning("live-replica", expiredLease);

            assertThat(claims.heartbeat(mine, "live-replica", validLease, 42)).isTrue();

            JobExecution row = executions.findById(mine).orElseThrow();
            assertThat(row.getLeaseExpiresAt()).isEqualTo(validLease);
            assertThat(row.getProgressPct()).isEqualTo(42);
            assertThat(claims.findExpiredLeases(reaperNow, REAPER_LIMIT))
                    .describedAs("a heartbeat must actually remove the row from the reaper's view")
                    .doesNotContain(mine);
        }

        /**
         * Fail closed. A worker whose row was taken away -- because its lease expired
         * during a long GC pause and a reaper reclaimed the work -- must find out from
         * its own heartbeat, so it can abandon the run instead of finishing it and
         * overwriting whoever owns it now. A heartbeat that returned true regardless
         * of ownership would turn a survivable pause into a duplicate execution with
         * two writers on one row.
         */
        @Test
        @DisplayName("a worker that no longer owns the row is told so")
        void heartbeatFailsClosedForANonOwner() {
            UUID notMine = insertRunning("current-owner", validLease);

            assertThat(claims.heartbeat(notMine, "previous-owner", reaperNow.plusSeconds(600), 99))
                    .describedAs("a heartbeat is an ownership check, not a blind update")
                    .isFalse();

            JobExecution row = executions.findById(notMine).orElseThrow();
            assertThat(row.getLeaseExpiresAt())
                    .describedAs("the impostor must not have moved the real owner's lease")
                    .isEqualTo(validLease);
            assertThat(row.getProgressPct()).isZero();
        }

        /** A terminal row has no lease to extend; heartbeating one is a lost race. */
        @Test
        @DisplayName("a heartbeat on an already-reaped execution returns false")
        void heartbeatFailsOnceTheRowIsTerminal() {
            UUID orphan = insertRunning("dead-replica-4", expiredLease);
            assertThat(claims.requeueExpired(orphan, reaperNow, "worker lease expired")).isTrue();

            assertThat(claims.heartbeat(orphan, "dead-replica-4", validLease, 50))
                    .describedAs("the worker learns its work was reclaimed and stops")
                    .isFalse();
        }
    }

    // --- helpers ------------------------------------------------------------

    /** A row in exactly the state a worker leaves behind when it is killed. */
    private UUID insertRunning(String workerId, Instant leaseExpiresAt) {
        Instant scheduledFor = startedAt.plusSeconds(rowCounter.incrementAndGet());
        return jdbc.queryForObject("""
                INSERT INTO job_executions
                    (job_id, status, trigger_type, scheduled_for, attempt, worker_id,
                     started_at, lease_expires_at, triggered_by, created_at)
                VALUES (?, 'RUNNING', 'SCHEDULED', ?, 0, ?, ?, ?, 'test:seed', now())
                RETURNING id
                """, UUID.class, jobId, Timestamp.from(scheduledFor), workerId,
                Timestamp.from(startedAt), Timestamp.from(leaseExpiresAt));
    }

    private int countRowsForJob() {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM job_executions WHERE job_id = ?", Integer.class, jobId);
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
