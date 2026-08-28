package com.example.scheduler.job.domain;

/**
 * The closed set of things this scheduler knows how to run.
 *
 * <p>This is an enum, not a class name or a command string, by design. There is no
 * code path in this application that executes a shell command, evaluates a script,
 * or resolves a class from user input. Adding a job type requires a code change and
 * a migration to the CHECK constraint on {@code jobs.job_type}.
 */
public enum JobType {
    /** Sleeps in observable steps. Exercises progress, cancellation and failure. */
    DELAYED_TASK,
    /** Aggregates rows from sample_orders. Real, deterministic, idempotent DB work. */
    DATA_SUMMARY
}
