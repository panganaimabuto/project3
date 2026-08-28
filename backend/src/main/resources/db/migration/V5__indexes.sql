-- The invariant that makes duplicate execution structurally impossible.
--
-- Partial, so a manual "run now" is never blocked by a scheduled run at the
-- same instant. Even with ShedLock misconfigured or a clock skewed, a second
-- materializer's INSERT for the same logical fire time fails here.
CREATE UNIQUE INDEX uq_exec_scheduled
    ON job_executions (job_id, scheduled_for, attempt)
    WHERE trigger_type = 'SCHEDULED';

-- The worker claim query: PENDING rows ordered by fire time.
CREATE INDEX idx_exec_claim
    ON job_executions (scheduled_for)
    WHERE status = 'PENDING';

-- The lease reaper: RUNNING rows whose lease has expired.
CREATE INDEX idx_exec_lease
    ON job_executions (lease_expires_at)
    WHERE status = 'RUNNING';

-- Execution history for one job, newest first.
CREATE INDEX idx_exec_history
    ON job_executions (job_id, scheduled_for DESC);

-- Cross-job operational feed, filtered by status.
CREATE INDEX idx_exec_status_time
    ON job_executions (status, scheduled_for DESC);

-- The materializer's due-job scan.
CREATE INDEX idx_jobs_due
    ON jobs (next_run_at)
    WHERE enabled = TRUE AND deleted_at IS NULL;

-- Job names are unique among live jobs only; a soft-deleted job frees its name.
CREATE UNIQUE INDEX uq_jobs_name_live
    ON jobs (name)
    WHERE deleted_at IS NULL;
