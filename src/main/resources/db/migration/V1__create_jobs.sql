CREATE TABLE jobs (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    idempotency_key varchar(200) NOT NULL UNIQUE,
    request_hash    char(64)     NOT NULL,
    target_url      text         NOT NULL,
    payload         jsonb        NOT NULL,
    status          varchar(16)  NOT NULL DEFAULT 'QUEUED'
        CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'DEAD')),
    attempts        int          NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    max_attempts    int          NOT NULL CHECK (max_attempts BETWEEN 1 AND 20),
    run_at          timestamptz  NOT NULL DEFAULT now(),
    locked_by       varchar(100),
    last_error      text,
    created_at      timestamptz  NOT NULL DEFAULT now(),
    finished_at     timestamptz
);

-- Partial index: holds only waiting jobs, so it stays small however many jobs have finished.
CREATE INDEX jobs_ready_idx ON jobs (run_at) WHERE status = 'QUEUED';
CREATE INDEX jobs_dead_idx ON jobs (created_at DESC) WHERE status = 'DEAD';
