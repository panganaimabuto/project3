-- Job definitions. One row per job; executions live in job_executions.
CREATE TABLE jobs (
    id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name                  TEXT        NOT NULL,
    description           TEXT,
    job_type              TEXT        NOT NULL,
    payload               JSONB       NOT NULL DEFAULT '{}'::jsonb,

    schedule_type         TEXT        NOT NULL,
    cron_expression       TEXT,
    run_at                TIMESTAMPTZ,
    -- IANA zone id. Cron fields are always interpreted in THIS zone, never the
    -- server's. Storage below is always a UTC instant.
    -- Default is CAT (Africa/Harare, UTC+2) -- where the operators are. UTC
    -- remains the storage and JVM zone; this is only how cron fields are read.
    timezone              TEXT        NOT NULL DEFAULT 'Africa/Harare',

    enabled               BOOLEAN     NOT NULL DEFAULT TRUE,
    -- Denormalised so the materializer is a single index scan instead of
    -- parsing every cron expression on every tick.
    next_run_at           TIMESTAMPTZ,

    max_attempts          INT         NOT NULL DEFAULT 1,
    backoff_base_seconds  INT         NOT NULL DEFAULT 30,
    max_concurrent        INT         NOT NULL DEFAULT 1,
    misfire_policy        TEXT        NOT NULL DEFAULT 'RUN_ONCE',

    version               BIGINT      NOT NULL DEFAULT 0,
    created_by            TEXT        NOT NULL,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at            TIMESTAMPTZ,

    CONSTRAINT ck_jobs_type CHECK (job_type IN ('DELAYED_TASK', 'DATA_SUMMARY')),
    CONSTRAINT ck_jobs_schedule_type CHECK (schedule_type IN ('ONE_OFF', 'RECURRING')),
    CONSTRAINT ck_jobs_misfire CHECK (misfire_policy IN ('RUN_ONCE', 'SKIP')),
    CONSTRAINT ck_jobs_attempts CHECK (max_attempts BETWEEN 1 AND 10),
    CONSTRAINT ck_jobs_backoff CHECK (backoff_base_seconds BETWEEN 1 AND 3600),
    CONSTRAINT ck_jobs_concurrency CHECK (max_concurrent BETWEEN 1 AND 20),
    -- A recurring job needs a cron; a one-off needs an instant. Enforced here so
    -- the invariant survives any code path, not just the service layer.
    CONSTRAINT ck_jobs_schedule_shape CHECK (
        (schedule_type = 'RECURRING' AND cron_expression IS NOT NULL AND run_at IS NULL)
     OR (schedule_type = 'ONE_OFF'   AND run_at IS NOT NULL AND cron_expression IS NULL)
    )
);

COMMENT ON COLUMN jobs.version IS 'Optimistic lock. A stale update yields 409, never a silent overwrite.';
