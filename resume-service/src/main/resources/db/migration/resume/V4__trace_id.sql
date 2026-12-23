-- The request that asked for parsing; the worker's logs and events carry it on.
ALTER TABLE resume ADD COLUMN trace_id VARCHAR(64);
