package com.example.scheduler.scheduling;

import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.MisfirePolicy;
import com.example.scheduler.job.domain.ScheduleType;
import com.example.scheduler.job.infra.JobRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides that a cron has fired, and writes that decision down.
 *
 * <p>This is half of the duplicate-prevention design. The <em>decision</em> is
 * serialised: every replica runs this tick, but {@link SchedulerLock} means only
 * one does any work per interval, so a single cron fire yields a single row.
 * Execution is the other half and is deliberately not serialised -- see
 * {@link Worker}, where {@code SKIP LOCKED} fans the work across every replica.
 *
 * <p>Serialise the decision, parallelise the work.
 *
 * <p>If this lock were ever to fail -- misconfiguration, clock skew, a lease
 * expiring early -- the partial unique index behind
 * {@link ExecutionClaimStore#materialize} still rejects the duplicate row. The
 * lock is an optimisation for the common case; the index is the guarantee.
 */
@Component
@ConditionalOnProperty(name = "app.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class Materializer {

    private static final Logger log = LoggerFactory.getLogger(Materializer.class);
    private static final int MAX_JOBS_PER_TICK = 500;

    private final JobRepository jobs;
    private final ExecutionClaimStore claims;
    private final CronScheduleCalculator scheduleCalculator;
    private final SchedulerMetrics metrics;
    private final SchedulerProperties properties;
    private final Clock clock;

    public Materializer(JobRepository jobs, ExecutionClaimStore claims,
                        CronScheduleCalculator scheduleCalculator, SchedulerMetrics metrics,
                        SchedulerProperties properties, Clock clock) {
        this.jobs = jobs;
        this.claims = claims;
        this.scheduleCalculator = scheduleCalculator;
        this.metrics = metrics;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.scheduler.materialize-interval-ms:5000}")
    @SchedulerLock(
            name = "materialize-due-jobs",
            // Must exceed the worst-case tick so a stalled replica cannot have its
            // lock stolen mid-tick...
            lockAtMostFor = "PT2M",
            // ...and must be held briefly even on an empty tick, so replicas with
            // slightly skewed clocks cannot both acquire it in the same window.
            lockAtLeastFor = "PT1S")
    @Transactional
    public void materializeDueJobs() {
        Instant now = clock.instant();
        List<Job> due = jobs.findDue(now, MAX_JOBS_PER_TICK);
        if (due.isEmpty()) {
            return;
        }

        int created = 0;
        for (Job job : due) {
            try {
                created += materializeOne(job, now) ? 1 : 0;
            } catch (RuntimeException ex) {
                // One malformed job must not stop the whole tick. Disable it so it
                // cannot spin, and leave a reason an operator can act on.
                log.error("Failed to materialize job id={} name={}; disabling it",
                        job.getId(), job.getName(), ex);
                job.setEnabled(false);
                job.setNextRunAt(null);
                job.touch(now);
            }
        }
        if (created > 0) {
            log.info("Materializer created {} execution(s) from {} due job(s)", created, due.size());
        }
        metrics.recordMaterializerTick(created);
    }

    private boolean materializeOne(Job job, Instant now) {
        Instant firedAt = job.getNextRunAt();
        if (firedAt == null) {
            return false;
        }

        boolean stale = Duration.between(firedAt, now)
                .compareTo(Duration.ofMinutes(properties.catchupGraceMinutes())) > 0;

        // A run this old means we were down. Firing it now is a choice, not a
        // default: SKIP realigns silently, RUN_ONCE fires once and then realigns.
        // Neither replays the whole backlog -- catch-up storms after an outage are
        // a classic scheduler incident.
        if (stale && job.getMisfirePolicy() == MisfirePolicy.SKIP) {
            log.warn("Job id={} name={} missed its {} window by more than {} minutes; "
                            + "SKIP policy realigns without running",
                    job.getId(), job.getName(), firedAt, properties.catchupGraceMinutes());
            advance(job, now);
            return false;
        }
        if (stale) {
            log.warn("Job id={} name={} is firing late for window {} (RUN_ONCE policy)",
                    job.getId(), job.getName(), firedAt);
        }

        boolean created = claims.materialize(job.getId(), firedAt, 0, UUID.randomUUID().toString());
        if (!created) {
            // Another replica won the race, or this window was already recorded.
            // Both are fine; the row exists exactly once either way.
            log.debug("Execution for job id={} window={} already existed", job.getId(), firedAt);
        }
        advance(job, now);
        return created;
    }

    /** Moves the job to its next fire time, or parks it if it will never fire again. */
    private void advance(Job job, Instant now) {
        Instant anchor = job.getNextRunAt() == null ? now : job.getNextRunAt();
        Optional<Instant> next = scheduleCalculator.nextFireTime(job, anchor);

        if (next.isEmpty()) {
            job.setNextRunAt(null);
            if (job.getScheduleType() == ScheduleType.ONE_OFF) {
                // A one-off has done its job. Disabling it keeps the list honest
                // rather than leaving a row that looks scheduled but never fires.
                job.setEnabled(false);
                log.info("One-off job id={} name={} has fired; disabling", job.getId(), job.getName());
            }
        } else {
            job.setNextRunAt(next.get());
        }
        job.touch(now);
    }
}
