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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The other half of the duplicate-prevention design (§4.2): <em>serialise the
 * decision, parallelise the work.</em>
 *
 * <p>The materializer is single-writer because a cron fire is a decision. Claiming
 * is the opposite: every replica must poll the same queue at the same time, and the
 * only thing standing between "eight replicas" and "eight workers running the same
 * execution" is {@code SELECT ... FOR UPDATE SKIP LOCKED}. There is no coordinator,
 * no broker, no leader here by design -- so the guarantee has to be demonstrated,
 * not asserted in a comment.
 *
 * <p>These tests seed a fixed set of PENDING rows and release K claimants from one
 * barrier. Two properties matter and both are tested:
 * <ul>
 *   <li><b>Disjointness.</b> No id is returned to two claimants. If this regressed
 *       -- {@code SKIP LOCKED} dropped, or the lock moved off the subquery -- two
 *       replicas would run the same job simultaneously. Duplicate execution, which
 *       is the exact failure the whole design exists to prevent.</li>
 *   <li><b>Non-blocking.</b> Claimants step over each other's locked rows instead of
 *       queueing behind them. Without {@code SKIP LOCKED}, plain {@code FOR UPDATE}
 *       would still be <em>correct</em> but would serialise every replica behind one
 *       row lock: adding replicas would add latency instead of throughput, and the
 *       horizontal-scaling claim in §4.2 would be false.</li>
 * </ul>
 *
 * <p>Isolation note: the seeded rows are dated in the distant past and the claim
 * cut-off is also in the past, so no other test's PENDING rows are eligible and the
 * union of claims can be attributed unambiguously. The job is soft-deleted while
 * seeding -- the claim query joins {@code jobs} and requires {@code deleted_at IS
 * NULL} -- and is only made visible at the moment the barrier releases.
 */
@DisplayName("Claim disjointness: SKIP LOCKED fans work across replicas without a coordinator")
class ClaimDisjointnessIntegrationTest extends AbstractIntegrationTest {

    private static final int SEEDED = 40;
    private static final int CLAIMANTS = 8;
    private static final int BATCH_SIZE = 10;

    /**
     * The seeded rows live in 2001 so that "everything due at or before this
     * instant" cannot possibly match a row created by any other test in the shared
     * context. Every id the race returns therefore belongs to this test.
     */
    private static final Instant ANCIENT = Instant.parse("2001-01-01T00:00:00Z");

    @Autowired
    private ExecutionClaimStore claims;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private JobExecutionRepository executions;

    @Autowired
    private JdbcTemplate jdbc;

    private UUID jobId;
    private final List<UUID> seeded = new ArrayList<>();
    private Instant claimCutoff;
    private Instant leaseExpiry;

    /** What one claimant came back with, and how long it waited to get it. */
    private record ClaimBatch(String workerId, List<UUID> ids, long elapsedMs) { }

    @BeforeEach
    void seedAQueueOfPendingWork() {
        Job job = new Job("test:" + getClass().getSimpleName(), Instant.now());
        job.setName("claim-disjointness-" + UUID.randomUUID());
        job.setJobType(JobType.DELAYED_TASK);
        job.setPayload(java.util.Map.<String, Object>of("durationSeconds", 1, "steps", 1));
        job.setScheduleType(ScheduleType.ONE_OFF);
        job.setRunAt(Instant.now().plus(Duration.ofDays(1)));
        // Invisible to the claim query until the race starts.
        job.softDelete(Instant.now());
        jobId = jobs.save(job).getId();

        seeded.clear();
        for (int i = 0; i < SEEDED; i++) {
            // Distinct scheduled_for per row, so uq_exec_scheduled is satisfied and
            // the ORDER BY in the claim query has something real to order by.
            Instant scheduledFor = ANCIENT.plusSeconds(i);
            seeded.add(jdbc.queryForObject("""
                    INSERT INTO job_executions
                        (job_id, status, trigger_type, scheduled_for, attempt, triggered_by, created_at)
                    VALUES (?, 'PENDING', 'SCHEDULED', ?, 0, 'test:seed', now())
                    RETURNING id
                    """, UUID.class, jobId, Timestamp.from(scheduledFor)));
        }

        claimCutoff = ANCIENT.plusSeconds(SEEDED + 60);
        leaseExpiry = claimCutoff.plusSeconds(60);
    }

    @AfterEach
    void parkTheTestData() {
        // Leave nothing claimable or reapable behind for later test classes.
        jdbc.update("UPDATE jobs SET deleted_at = now() WHERE id = ?", jobId);
    }

    @Nested
    @DisplayName("Eight replicas claiming at once")
    class ConcurrentClaimants {

        /**
         * The core invariant: a row is handed to exactly one claimant, ever.
         *
         * <p>Production consequence of a regression: two replicas would both mark
         * the same execution RUNNING (the second silently overwriting the first's
         * worker_id), both handlers would run, and the operator would see one
         * execution row for two real side effects -- the failure mode that is
         * invisible in the console and only shows up in the downstream system.
         */
        @Test
        @DisplayName("no execution is ever claimed by two workers")
        void claimsAreDisjointAcrossAllClaimants() throws Exception {
            List<ClaimBatch> batches = raceToClaim(CLAIMANTS, BATCH_SIZE);

            List<UUID> allClaimed = batches.stream().flatMap(b -> b.ids().stream()).toList();
            Set<UUID> distinct = new HashSet<>(allClaimed);

            assertThat(allClaimed)
                    .describedAs("every claimed id must be unique across ALL claimants")
                    .hasSameSizeAs(distinct);
            assertThat(distinct)
                    .describedAs("no claimant may invent work that was not seeded")
                    .isSubsetOf(seeded);
            assertThat(distinct.size())
                    .describedAs("the union can never exceed what was queued")
                    .isLessThanOrEqualTo(SEEDED);

            // Whatever was not claimed is still PENDING: nothing was lost in the race.
            assertThat(countByStatus("PENDING")).isEqualTo(SEEDED - distinct.size());
            assertThat(countByStatus("RUNNING")).isEqualTo(distinct.size());
        }

        /**
         * Claiming must be lock-free-ish, not merely correct. Eight claimants
         * contending for one queue complete in well under a second in practice; the
         * bound here is deliberately loose so it fails only on a genuine change of
         * behaviour -- {@code SKIP LOCKED} removed, or a transaction left open
         * around the claim -- rather than on a slow CI machine.
         *
         * <p>Without SKIP LOCKED, seven of the eight claimants would block on the
         * first claimant's row locks for the duration of its transaction. Adding
         * replicas would then reduce throughput.
         */
        @Test
        @DisplayName("no claimant blocks waiting on another claimant's rows")
        void claimantsDoNotBlockEachOther() throws Exception {
            long start = System.nanoTime();
            List<ClaimBatch> batches = raceToClaim(CLAIMANTS, BATCH_SIZE);
            long totalMs = (System.nanoTime() - start) / 1_000_000;

            assertThat(totalMs)
                    .describedAs("%d contending claimants took %d ms; SKIP LOCKED should make "
                            + "them step over each other, not queue", CLAIMANTS, totalMs)
                    .isLessThan(5_000);
            for (ClaimBatch batch : batches) {
                assertThat(batch.elapsedMs())
                        .describedAs("claimant %s waited %d ms", batch.workerId(), batch.elapsedMs())
                        .isLessThan(5_000);
            }
        }

        /**
         * A claim is not just a row-selection: it is the transition that gives one
         * worker exclusive, time-bounded ownership. Each of worker_id, started_at
         * and lease_expires_at is load-bearing -- without the lease, a replica that
         * is kill -9'd leaves the row RUNNING forever (§4.4).
         */
        @Test
        @DisplayName("a claimed row is RUNNING, owned by its claimant, and leased")
        void everyClaimedRowCarriesItsOwnersLease() throws Exception {
            List<ClaimBatch> batches = raceToClaim(CLAIMANTS, BATCH_SIZE);

            for (ClaimBatch batch : batches) {
                for (UUID id : batch.ids()) {
                    JobExecution row = executions.findById(id).orElseThrow();
                    assertThat(row.getStatus()).isEqualTo(ExecutionStatus.RUNNING);
                    assertThat(row.getWorkerId())
                            .describedAs("row %s must be owned by the worker that claimed it", id)
                            .isEqualTo(batch.workerId());
                    assertThat(row.getStartedAt()).isEqualTo(claimCutoff);
                    assertThat(row.getLeaseExpiresAt())
                            .describedAs("an unleased RUNNING row can never be recovered")
                            .isEqualTo(leaseExpiry);
                }
            }
        }
    }

    @Nested
    @DisplayName("Draining the queue")
    class Draining {

        /**
         * The end-to-end property the fan-out exists for: N replicas polling the same
         * queue with no coordinator between them consume every item exactly once, and
         * the queue empties. Neither loss (a row silently skipped forever) nor
         * duplication (a row consumed twice) is acceptable.
         */
        @Test
        @DisplayName("eight claimants drain the whole queue, each row consumed exactly once")
        void theQueueDrainsExactlyOnce() throws Exception {
            List<ClaimBatch> batches = raceToDrain(CLAIMANTS, BATCH_SIZE);

            List<UUID> allClaimed = batches.stream().flatMap(b -> b.ids().stream()).toList();
            assertThat(allClaimed)
                    .describedAs("every seeded row claimed exactly once, none twice, none lost")
                    .containsExactlyInAnyOrderElementsOf(seeded);
            assertThat(countByStatus("PENDING")).isZero();
            assertThat(countByStatus("RUNNING")).isEqualTo(SEEDED);
        }
    }

    // --- helpers ------------------------------------------------------------

    /** Each claimant makes exactly one claim call, all released together. */
    private List<ClaimBatch> raceToClaim(int claimants, int batchSize) throws Exception {
        return race(claimants, workerId -> {
            long started = System.nanoTime();
            List<UUID> ids = claims.claimDue(workerId, claimCutoff, leaseExpiry, batchSize);
            return new ClaimBatch(workerId, ids, (System.nanoTime() - started) / 1_000_000);
        });
    }

    /** Each claimant keeps claiming until the queue gives it nothing back. */
    private List<ClaimBatch> raceToDrain(int claimants, int batchSize) throws Exception {
        return race(claimants, workerId -> {
            long started = System.nanoTime();
            List<UUID> mine = new ArrayList<>();
            int consecutiveEmptyPolls = 0;
            for (int poll = 0; poll < SEEDED * 3; poll++) {
                List<UUID> batch = claims.claimDue(workerId, claimCutoff, leaseExpiry, batchSize);
                if (batch.isEmpty()) {
                    // An empty batch does not prove the queue is empty: SKIP LOCKED
                    // also returns nothing when every remaining row is momentarily
                    // locked by a peer. A real worker polls again, and so does this.
                    if (++consecutiveEmptyPolls >= 3) {
                        break;
                    }
                    Thread.sleep(25);
                    continue;
                }
                consecutiveEmptyPolls = 0;
                mine.addAll(batch);
            }
            return new ClaimBatch(workerId, mine, (System.nanoTime() - started) / 1_000_000);
        });
    }

    /**
     * Releases {@code claimants} workers into the claim query at the same instant.
     *
     * <p>The main thread is a barrier party too: it makes the job visible to the
     * claim query only once every worker is already waiting, which closes the window
     * in which anything else could have claimed these rows first.
     */
    private List<ClaimBatch> race(int claimants, ClaimAction action) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(claimants + 1);
        ExecutorService pool = Executors.newFixedThreadPool(claimants);
        try {
            List<Future<ClaimBatch>> futures = new ArrayList<>();
            for (int i = 0; i < claimants; i++) {
                String workerId = "replica-" + i;
                futures.add(pool.submit(() -> {
                    barrier.await(20, TimeUnit.SECONDS);
                    return action.claim(workerId);
                }));
            }

            jdbc.update("UPDATE jobs SET deleted_at = NULL WHERE id = ?", jobId);
            barrier.await(20, TimeUnit.SECONDS);

            List<ClaimBatch> batches = new ArrayList<>();
            for (Future<ClaimBatch> future : futures) {
                batches.add(future.get(60, TimeUnit.SECONDS));
            }
            return batches;
        } finally {
            pool.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface ClaimAction {
        ClaimBatch claim(String workerId) throws Exception;
    }

    /** Scoped to this test's job: the shared context's tables are never empty. */
    private int countByStatus(String status) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM job_executions WHERE job_id = ? AND status = ?",
                Integer.class, jobId, status);
        return count == null ? 0 : count;
    }
}
