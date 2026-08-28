package com.example.scheduler.scheduling;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Tuning knobs for the materializer, the worker pool and the lease reaper. */
@ConfigurationProperties(prefix = "app.scheduler")
public record SchedulerProperties(
        /* How often each replica attempts the materializer tick. Only the
         * replica holding the ShedLock lock does any work. */
        long materializeIntervalMs,

        /* How often every replica polls for claimable work. */
        long workerPollIntervalMs,

        /* Rows claimed per poll, per replica. */
        int workerBatchSize,

        /* How long a claim is valid before the reaper may take it back. Must
         * comfortably exceed the heartbeat interval. */
        int leaseDurationSeconds,

        long reaperIntervalMs,

        /* A scheduled run older than this is treated as a misfire rather than
         * as work that is merely late. */
        int catchupGraceMinutes,

        /* Ceiling on concurrently executing jobs per replica. */
        int maxConcurrentPerInstance) {

    public SchedulerProperties {
        if (materializeIntervalMs <= 0) materializeIntervalMs = 5_000;
        if (workerPollIntervalMs <= 0) workerPollIntervalMs = 1_000;
        if (workerBatchSize <= 0) workerBatchSize = 5;
        if (leaseDurationSeconds <= 0) leaseDurationSeconds = 60;
        if (reaperIntervalMs <= 0) reaperIntervalMs = 30_000;
        if (catchupGraceMinutes <= 0) catchupGraceMinutes = 60;
        if (maxConcurrentPerInstance <= 0) maxConcurrentPerInstance = 10;
    }

    /** Heartbeat at a third of the lease, so two misses still leave headroom. */
    public long heartbeatIntervalMs() {
        return Math.max(1_000L, leaseDurationSeconds * 1_000L / 3);
    }
}
