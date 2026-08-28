package com.example.scheduler.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.scheduler.AbstractIntegrationTest;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.job.domain.ScheduleType;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * R2, the headline deliverable: <em>the same scheduled execution is never
 * processed twice in a multi-instance deployment.</em>
 *
 * <p>ARCHITECTURE.md §4.2 makes a specific claim, and this class is the evidence
 * for it. The claim is not "ShedLock stops the second materializer" -- that is
 * only an optimisation, and locks fail: clocks skew, leases expire early, a
 * replica pauses for a long GC and wakes up believing it still holds the lock.
 * The claim is that a duplicate row is <em>structurally impossible</em>, because
 * {@code uq_exec_scheduled} is a partial unique index on
 * {@code (job_id, scheduled_for, attempt) WHERE trigger_type = 'SCHEDULED'}.
 *
 * <p>So these tests deliberately do the thing ShedLock is supposed to prevent:
 * they call {@link ExecutionClaimStore#materialize} from many threads at the same
 * instant, with no lock of any kind held, and assert the database holds the line
 * anyway. If any test here regresses, two replicas ticking in the same second
 * would each create a row for one cron fire, two workers would claim them, and
 * the customer's daily reconciliation report would run twice.
 *
 * <p>Isolation note: {@link AbstractIntegrationTest} is a shared {@code
 * @SpringBootTest} context, so the tables are never empty. Every assertion here
 * is scoped to the job this test created, never to a global row count, and each
 * test's job is created already soft-deleted so that no worker or materializer
 * elsewhere in the suite can touch its rows.
 */
@DisplayName("Duplicate prevention (R2): one cron fire can only ever be one row")
class DuplicatePreventionIntegrationTest extends AbstractIntegrationTest {

    private static final int RACERS = 8;

    @Autowired
    private ExecutionClaimStore claims;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private JdbcTemplate jdbc;

    private UUID jobId;

    /** The logical fire time under contention -- one instant, one row, forever. */
    private Instant window;

    @BeforeEach
    void createTheJobUnderTest() {
        Job job = new Job("test:" + getClass().getSimpleName(), Instant.now());
        job.setName("dup-prevention-" + UUID.randomUUID());
        job.setJobType(JobType.DELAYED_TASK);
        job.setPayload(java.util.Map.<String, Object>of("durationSeconds", 1, "steps", 1));
        job.setScheduleType(ScheduleType.ONE_OFF);
        job.setRunAt(Instant.now().plus(Duration.ofDays(1)));
        // Soft-deleted on purpose: the claim query joins `jobs` and requires
        // deleted_at IS NULL, so these rows are invisible to any worker that may
        // be polling in this shared context. materialize() does not join `jobs`,
        // so the behaviour under test is unaffected.
        job.softDelete(Instant.now());
        jobId = jobs.save(job).getId();

        // Milliseconds, because timestamptz has microsecond precision and this
        // instant is used as an equality key on both the write and the read side.
        window = Instant.now().plus(Duration.ofHours(6)).truncatedTo(ChronoUnit.MILLIS);
    }

    @AfterEach
    void parkTheTestData() {
        // Belt and braces: leave nothing claimable behind for later test classes.
        jdbc.update("UPDATE jobs SET deleted_at = now() WHERE id = ?", jobId);
    }

    @Nested
    @DisplayName("Concurrent materializers")
    class ConcurrentMaterializers {

        /**
         * The two-replica case, which is what actually happens in production when
         * ShedLock's lock expires early or two containers start with skewed clocks.
         *
         * <p>Invariant: for one (job, fire time, attempt) exactly one INSERT wins.
         * Regression in production = the same scheduled run executes twice.
         */
        @Test
        @DisplayName("two replicas materializing the same window: exactly one row, exactly one winner")
        void twoSimultaneousMaterializersProduceOneRow() throws Exception {
            List<Boolean> results = race(2, () ->
                    claims.materialize(jobId, window, 0, UUID.randomUUID().toString()));

            assertThat(results).describedAs("exactly one caller may believe it created the row")
                    .containsExactlyInAnyOrder(true, false);
            assertThat(scheduledRowsInWindow(0)).isEqualTo(1);
        }

        /**
         * The same invariant under real pressure. Two threads can win by luck of
         * scheduling; eight threads released from one barrier genuinely overlap
         * inside Postgres, so this is the test that exercises ON CONFLICT under
         * concurrent insertion rather than sequentially.
         */
        @Test
        @DisplayName("eight replicas materializing the same window: still exactly one row")
        void eightSimultaneousMaterializersProduceOneRow() throws Exception {
            List<Boolean> results = race(RACERS, () ->
                    claims.materialize(jobId, window, 0, UUID.randomUUID().toString()));

            assertThat(results).hasSize(RACERS);
            assertThat(results.stream().filter(Boolean::booleanValue).count())
                    .describedAs("one and only one of %d racers created the row", RACERS)
                    .isEqualTo(1);
            assertThat(scheduledRowsInWindow(0)).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("The guarantee is the index, not a lock")
    class TheGuaranteeIsTheIndex {

        /**
         * The distinction the design rests on. Called sequentially -- no barrier, no
         * contention, no lock anywhere in the process -- materialize is idempotent
         * per window. That can only come from the database, because there is nothing
         * else in play: {@link ExecutionClaimStore} holds no state and no monitor.
         *
         * <p>Regression here means duplicate prevention had quietly moved into
         * application state, which does not survive a second JVM.
         */
        @Test
        @DisplayName("repeated sequential materialization of one window is idempotent")
        void materializeIsIdempotentWithoutAnyLockHeld() {
            List<Boolean> results = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                results.add(claims.materialize(jobId, window, 0, UUID.randomUUID().toString()));
            }

            assertThat(results).containsExactly(true, false, false, false, false);
            assertThat(scheduledRowsInWindow(0)).isEqualTo(1);
        }

        /**
         * Proof by contradiction that the index -- not {@code ON CONFLICT DO
         * NOTHING} -- is what makes the duplicate impossible. A raw INSERT with no
         * conflict clause, i.e. any future code path that forgets the idiom, is
         * rejected by Postgres itself.
         */
        @Test
        @DisplayName("a raw second INSERT for the same window is rejected by the database")
        void theDatabaseItselfRejectsASecondScheduledRow() {
            assertThat(claims.materialize(jobId, window, 0, "first")).isTrue();

            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO job_executions
                        (job_id, status, trigger_type, scheduled_for, attempt, triggered_by, created_at)
                    VALUES (?, 'PENDING', 'SCHEDULED', ?, 0, 'test:raw-insert', now())
                    """, jobId, Timestamp.from(window)))
                    .describedAs("uq_exec_scheduled must reject this without help from application code")
                    .isInstanceOf(DuplicateKeyException.class);

            assertThat(scheduledRowsInWindow(0)).isEqualTo(1);
        }

        /**
         * The invariant is a schema artefact, so it is asserted against the schema.
         * A migration that widened, dropped or un-partialed this index would pass
         * every other test in this file on a quiet database and fail in production
         * under load; this one fails immediately.
         */
        @Test
        @DisplayName("uq_exec_scheduled is unique, partial, and keyed on (job_id, scheduled_for, attempt)")
        void theInvariantExistsInTheSchema() {
            String indexDef = jdbc.queryForObject(
                    "SELECT indexdef FROM pg_indexes WHERE indexname = 'uq_exec_scheduled'",
                    String.class);

            assertThat(indexDef).isNotNull();
            assertThat(indexDef)
                    .contains("UNIQUE")
                    .contains("job_id", "scheduled_for", "attempt")
                    .contains("trigger_type = 'SCHEDULED'");
        }
    }

    @Nested
    @DisplayName("What the invariant deliberately does NOT block")
    class DeliberateExemptions {

        /**
         * The index is partial for a reason: an operator pressing "Run now" during
         * the same second as a scheduled fire must still get their run. If this
         * regressed (index made total), run-now would fail with a 500 exactly when
         * an operator is trying to intervene during an incident -- the worst
         * possible moment. §4.2, "partial, so manual run-now is never blocked".
         */
        @Test
        @DisplayName("a MANUAL run at the same instant is still allowed")
        void manualTriggerIsExemptFromTheScheduledUniquenessRule() {
            assertThat(claims.materialize(jobId, window, 0, "scheduled-run")).isTrue();

            UUID manualId = jdbc.queryForObject("""
                    INSERT INTO job_executions
                        (job_id, status, trigger_type, scheduled_for, attempt, triggered_by, created_at)
                    VALUES (?, 'PENDING', 'MANUAL', ?, 0, 'test:operator', now())
                    RETURNING id
                    """, UUID.class, jobId, Timestamp.from(window));

            assertThat(manualId).isNotNull();
            assertThat(scheduledRowsInWindow(0)).isEqualTo(1);
            assertThat(rowsInWindow("MANUAL", 0)).isEqualTo(1);
        }

        /**
         * Retries are new rows, not mutations of the failed one (§4.5), so the
         * uniqueness key includes `attempt`. If attempt were dropped from the index,
         * no failed job could ever be retried -- the retry INSERT would silently
         * conflict away and the job would look like it simply stopped.
         */
        @Test
        @DisplayName("a second attempt at the same window is allowed: retries are new rows")
        void adifferentAttemptForTheSameWindowIsAllowed() {
            assertThat(claims.materialize(jobId, window, 0, "attempt-0")).isTrue();
            assertThat(claims.materialize(jobId, window, 1, "attempt-1")).isTrue();

            // ...and each attempt is itself unique.
            assertThat(claims.materialize(jobId, window, 1, "attempt-1-again")).isFalse();

            assertThat(scheduledRowsInWindow(0)).isEqualTo(1);
            assertThat(scheduledRowsInWindow(1)).isEqualTo(1);
        }
    }

    // --- helpers ------------------------------------------------------------

    /** Releases {@code threads} callers into {@code action} at the same instant. */
    private <T> List<T> race(int threads, Callable<T> action) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    // No thread proceeds until every thread has arrived, so the
                    // calls genuinely overlap rather than merely being submitted
                    // close together.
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

    private int scheduledRowsInWindow(int attempt) {
        return rowsInWindow("SCHEDULED", attempt);
    }

    /** Always scoped to this test's job: the shared context's tables are not empty. */
    private int rowsInWindow(String triggerType, int attempt) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM job_executions
                 WHERE job_id = ? AND scheduled_for = ? AND attempt = ? AND trigger_type = ?
                """, Integer.class, jobId, Timestamp.from(window), attempt, triggerType);
        return count == null ? 0 : count;
    }
}
