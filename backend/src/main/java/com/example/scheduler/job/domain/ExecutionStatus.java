package com.example.scheduler.job.domain;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** Lifecycle of a single execution attempt. */
public enum ExecutionStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    CANCELLED;

    private static final Map<ExecutionStatus, Set<ExecutionStatus>> ALLOWED = Map.of(
            PENDING, EnumSet.of(RUNNING, CANCELLED),
            // RUNNING may return to PENDING when the lease reaper re-queues a
            // execution that was orphaned by a dead worker.
            RUNNING, EnumSet.of(SUCCESS, FAILED, CANCELLED, PENDING),
            SUCCESS, EnumSet.noneOf(ExecutionStatus.class),
            FAILED, EnumSet.noneOf(ExecutionStatus.class),
            CANCELLED, EnumSet.noneOf(ExecutionStatus.class));

    public boolean canTransitionTo(ExecutionStatus target) {
        return ALLOWED.get(this).contains(target);
    }

    public boolean isTerminal() {
        return ALLOWED.get(this).isEmpty();
    }
}
