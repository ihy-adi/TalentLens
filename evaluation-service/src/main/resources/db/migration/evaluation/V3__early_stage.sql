-- Stage changes of applications not known yet, which happens when the application's own event failed and
-- is replayed later. Taken over when it arrives.
CREATE TABLE early_stage (
    application_id UUID PRIMARY KEY,
    stage          VARCHAR(20) NOT NULL,
    source_version BIGINT      NOT NULL
);
