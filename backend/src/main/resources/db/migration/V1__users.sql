-- Users and roles. Passwords are BCrypt hashes; plaintext never touches the DB.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE users (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    username      TEXT        NOT NULL,
    password_hash TEXT        NOT NULL,
    role          TEXT        NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_users_username UNIQUE (username),
    CONSTRAINT ck_users_role CHECK (role IN ('ADMIN', 'VIEWER'))
);

COMMENT ON TABLE users IS 'Console operators. ADMIN may mutate jobs and trigger runs; VIEWER is read-only.';
