-- Lets cleanup find the oldest finished jobs without scanning the table.
-- Building it blocks writes for a moment. On a large live table, use CREATE INDEX CONCURRENTLY instead.
CREATE INDEX jobs_finished_idx ON jobs (finished_at) WHERE status = 'SUCCEEDED';
