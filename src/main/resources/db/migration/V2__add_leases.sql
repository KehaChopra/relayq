-- A running job belongs to its worker only until lease_until, unless the worker renews it.
-- lease_token goes up on every claim and never resets, so a result from an old claim can be refused.
ALTER TABLE jobs ADD COLUMN lease_until timestamptz;
ALTER TABLE jobs ADD COLUMN lease_token bigint NOT NULL DEFAULT 0;

UPDATE jobs SET lease_until = now() WHERE status = 'RUNNING';
ALTER TABLE jobs ADD CONSTRAINT running_jobs_have_a_lease
    CHECK (status <> 'RUNNING' OR lease_until IS NOT NULL);

CREATE INDEX jobs_lease_idx ON jobs (lease_until) WHERE status = 'RUNNING';
