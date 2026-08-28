package com.example.scheduler.execution;

import com.example.scheduler.job.domain.JobType;
import java.util.Map;

/**
 * Everything this scheduler knows how to run.
 *
 * <p>Sealed on purpose. The set of executable behaviours is fixed at compile time,
 * so there is no registry lookup by user-supplied name, no reflection, and no
 * path by which a payload field could name code to run. Combined with the
 * {@link JobType} enum and the CHECK constraint on {@code jobs.job_type}, adding
 * a job type requires a code change and a migration.
 */
public sealed interface JobHandler permits DelayedTaskHandler, DataSummaryHandler {

    JobType type();

    /**
     * Runs the job.
     *
     * @return a JSON-serialisable result stored on the execution row and shown
     *         in the console. Return an empty map when there is nothing to show.
     * @throws JobCancelledException when the handler observed a cancel request
     * @throws Exception any failure; the message is recorded as the failure reason
     */
    Map<String, Object> execute(JobContext context) throws Exception;
}
