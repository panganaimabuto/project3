-- ShedLock's lock table. Guards the materializer so exactly one replica
-- decides that a cron has fired, per tick.
CREATE TABLE shedlock (
    name       TEXT        NOT NULL,
    lock_until TIMESTAMPTZ NOT NULL,
    locked_at  TIMESTAMPTZ NOT NULL,
    locked_by  TEXT        NOT NULL,
    PRIMARY KEY (name)
);
