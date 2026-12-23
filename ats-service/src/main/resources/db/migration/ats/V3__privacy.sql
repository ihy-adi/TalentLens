-- Finds candidates whose data is due for removal.
CREATE INDEX idx_candidate_last_activity ON candidate (last_activity_at);

-- Lets a candidate, who has no account, see and erase their data. Only a hash is stored, so reading this
-- table does not give access. One link per candidate: a new one replaces the old.
CREATE TABLE privacy_link (
    candidate_id UUID PRIMARY KEY REFERENCES candidate (id) ON DELETE CASCADE,
    token_hash   VARCHAR(64) NOT NULL UNIQUE,
    created_by   UUID        NOT NULL,
    expires_at   TIMESTAMPTZ NOT NULL
);
