package com.example.scheduler.scheduling;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Recovers work orphaned by a replica that died mid-execution.
 *
 * <p>This is the case most schedulers get wrong. If a worker is {@code kill -9}'d
 * -- or its container is evicted, or a deploy rolls it -- its claimed rows sit in
 * RUNNING for ever, invisible to the claim query, and the job silently stops
 * happening. Because every claim carries a lease that the worker must keep
 * extending, a dead worker's rows become detectable within one lease period.
 *
 * <p>This is also why the scheduler's guarantee is honestly stated as
 * <em>at-least-once</em>: a handler that crashed half way through may be run
 * again. Both demo handlers are idempotent for that reason. Claiming
 * exactly-once here would be false.
 *
 * <p>Runs under its own ShedLock lock, separate from the materializer's, so a slow
 * materializer tick cannot delay recovery.
 */
@Component
@ConditionalOnProperty(name = "app.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class LeaseReaper {

    private static final Logger log = LoggerFactory.getLogger(LeaseReaper.class);
    private static final int MAX_PER_TICK = 100;

    private final ExecutionClaimStore claims;
    private final SchedulerMetrics metrics;
    private final Clock clock;

    public LeaseReaper(ExecutionClaimStore claims, SchedulerMetrics metrics, Clock clock) {
        this.claims = claims;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.scheduler.reaper-interval-ms:30000}")
    @SchedulerLock(name = "reap-expired-leases", lockAtMostFor = "PT2M", lockAtLeastFor = "PT1S")
    public void reapExpiredLeases() {
        Instant now = clock.instant();
        List<UUID> expired = claims.findExpiredLeases(now, MAX_PER_TICK);
        if (expired.isEmpty()) {
            return;
        }

        int reclaimed = 0;
        for (UUID executionId : expired) {
            boolean terminated = claims.requeueExpired(executionId, now,
                    "The worker holding this execution stopped reporting. Its lease "
                            + "expired, so the run was terminated and reclaimed.");
            if (terminated) {
                reclaimed++;
                metrics.recordLeaseExpired();
            }
            // A false result means the worker finished in the gap between the scan
            // and this update. That is the happy path, and the guarded UPDATE is
            // exactly what makes it safe.
        }

        if (reclaimed > 0) {
            log.warn("Reclaimed {} execution(s) whose worker lease had expired. "
                    + "This normally means a replica was killed mid-run.", reclaimed);
        }
    }
}
