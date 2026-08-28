-- One row per attempted run. Append-mostly; the sole source of operational truth.
CREATE TABLE job_executions (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    job_id              UUID        NOT NULL REFERENCES jobs (id) ON DELETE CASCADE,

    status              TEXT        NOT NULL,
    trigger_type        TEXT        NOT NULL,

    -- The logical fire time. Together with (job_id, attempt) this is the
    -- idempotency key for scheduled runs -- see the unique index in V5.
    scheduled_for       TIMESTAMPTZ NOT NULL,
    started_at          TIMESTAMPTZ,
    finished_at         TIMESTAMPTZ,
    duration_ms         BIGINT,

    attempt             INT         NOT NULL DEFAULT 0,
    parent_execution_id UUID        REFERENCES job_executions (id) ON DELETE SET NULL,

    -- Claim/lease bookkeeping. A RUNNING row whose lease expires is reclaimed
    -- by the reaper, which is how we survive a kill -9 on a replica.
    worker_id           TEXT,
    lease_expires_at    TIMESTAMPTZ,
    cancel_requested    BOOLEAN     NOT NULL DEFAULT FALSE,
    progress_pct        INT         NOT NULL DEFAULT 0,

    result_json         JSONB,
    failure_type        TEXT,
    failure_reason      TEXT,

    correlation_id      TEXT,
    triggered_by        TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ck_exec_status CHECK (status IN ('PENDING','RUNNING','SUCCESS','FAILED','CANCELLED')),
    CONSTRAINT ck_exec_trigger CHECK (trigger_type IN ('SCHEDULED','MANUAL')),
    CONSTRAINT ck_exec_progress CHECK (progress_pct BETWEEN 0 AND 100)
);

COMMENT ON COLUMN job_executions.duration_ms IS
    'Persisted rather than computed on read so metrics stay a plain aggregate.';
