package com.example.scheduler.job.domain;

/** Why an execution exists. */
public enum TriggerType {
    /** Materialised from the job's schedule. Covered by the uniqueness invariant. */
    SCHEDULED,
    /** An operator pressed "run now". Deliberately exempt from that invariant. */
    MANUAL
}
