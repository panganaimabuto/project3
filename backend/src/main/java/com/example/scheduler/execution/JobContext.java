package com.example.scheduler.execution;

import java.util.UUID;

/**
 * What a handler is allowed to do with the outside world.
 *
 * <p>Deliberately narrow. A handler can report progress, ask whether it has been
 * cancelled, and read its own typed payload. It cannot reach the scheduler, the
 * job table, or anything that would let a job reschedule or re-enter itself.
 */
public interface JobContext {

    UUID executionId();

    UUID jobId();

    /** The payload, already bound to this job type's record and validated. */
    Object payload();

    /**
     * Reports progress and extends the lease.
     *
     * @return false if this worker no longer owns the execution -- the reaper
     *         reclaimed it, or an operator cancelled it. A handler that keeps
     *         working after a false return is doing work nobody will record.
     */
    boolean heartbeat(int progressPct);

    /** True once an operator has asked this run to stop. */
    boolean isCancelRequested();

    /**
     * Convenience for the common shape: call between units of work and let the
     * exception unwind.
     */
    default void checkCancelled() {
        if (isCancelRequested()) {
            throw new JobCancelledException("Cancellation observed by the handler");
        }
    }
}
