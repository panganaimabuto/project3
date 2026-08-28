package com.example.scheduler.job.domain;

/**
 * What to do when the scheduler was down across one or more fire times.
 *
 * <p>Silent catch-up storms after an outage are a classic scheduler incident, so
 * the behaviour is an explicit per-job choice rather than an implicit default.
 */
public enum MisfirePolicy {
    /** Fire once for the missed window, then realign to the normal schedule. */
    RUN_ONCE,
    /** Skip everything missed and realign to the next future fire time. */
    SKIP
}
