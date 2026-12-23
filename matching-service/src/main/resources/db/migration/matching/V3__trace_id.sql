-- The request that last asked for this score; the worker's events carry it on.
ALTER TABLE match_score ADD COLUMN trace_id VARCHAR(64);
