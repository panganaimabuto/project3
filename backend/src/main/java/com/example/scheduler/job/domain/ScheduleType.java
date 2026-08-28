package com.example.scheduler.job.domain;

public enum ScheduleType {
    /** Runs once at a fixed instant, then never again. */
    ONE_OFF,
    /** Runs repeatedly on a cron expression, interpreted in the job's timezone. */
    RECURRING
}
