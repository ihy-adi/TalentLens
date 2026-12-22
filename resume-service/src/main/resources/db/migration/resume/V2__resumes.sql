-- Uploaded resumes, what was parsed from them, and small read models built from ats-service events.

CREATE TABLE resume (
    id                UUID PRIMARY KEY,
    candidate_id      UUID         NOT NULL,
    storage_key       VARCHAR(200) NOT NULL,
    original_filename VARCHAR(255) NOT NULL,
    content_type      VARCHAR(100) NOT NULL,
    size_bytes        BIGINT       NOT NULL,
    sha256            VARCHAR(64)  NOT NULL,
    status            VARCHAR(16)  NOT NULL CHECK (status IN ('UPLOADED', 'PARSING', 'PARSED', 'FAILED')),
    parse_attempts    INT          NOT NULL DEFAULT 0,
    -- UPLOADED: do not start before this time. PARSING: the worker is presumed dead after it.
    next_attempt_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    error_message     TEXT,
    uploaded_by       UUID         NOT NULL,
    uploaded_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    parsed_at         TIMESTAMPTZ,
    CONSTRAINT uq_resume_candidate_file UNIQUE (candidate_id, sha256)
);
CREATE INDEX idx_resume_parse_queue ON resume (next_attempt_at) WHERE status IN ('UPLOADED', 'PARSING');

CREATE TABLE parsed_resume (
    resume_id               UUID PRIMARY KEY REFERENCES resume (id) ON DELETE CASCADE,
    raw_text                TEXT          NOT NULL,
    anonymized_text         TEXT          NOT NULL,
    anonymized_job_titles   TEXT[]        NOT NULL,
    total_years_experience  NUMERIC(4, 1) NOT NULL,
    highest_education_level VARCHAR(16)
        CHECK (highest_education_level IN ('HIGH_SCHOOL', 'DIPLOMA', 'BACHELORS', 'MASTERS', 'DOCTORATE', 'OTHER')),
    parser_version          VARCHAR(32)   NOT NULL
);

CREATE TABLE resume_skill (
    id             UUID PRIMARY KEY,
    resume_id      UUID          NOT NULL REFERENCES parsed_resume (resume_id) ON DELETE CASCADE,
    skill_name     VARCHAR(100)  NOT NULL,
    confidence     NUMERIC(3, 2) NOT NULL CHECK (confidence BETWEEN 0 AND 1),
    source_section VARCHAR(16)   NOT NULL,
    mention_count  INT           NOT NULL,
    CONSTRAINT uq_resume_skill UNIQUE (resume_id, skill_name)
);

CREATE TABLE resume_experience (
    id         UUID PRIMARY KEY,
    resume_id  UUID NOT NULL REFERENCES parsed_resume (resume_id) ON DELETE CASCADE,
    position   INT  NOT NULL,
    company    TEXT,
    title      TEXT,
    start_date DATE NOT NULL,
    end_date   DATE -- null = current job
);
CREATE INDEX idx_resume_experience ON resume_experience (resume_id);

CREATE TABLE resume_education (
    id              UUID PRIMARY KEY,
    resume_id       UUID        NOT NULL REFERENCES parsed_resume (resume_id) ON DELETE CASCADE,
    position        INT         NOT NULL,
    institution     TEXT,
    degree          TEXT,
    level           VARCHAR(16) NOT NULL
        CHECK (level IN ('HIGH_SCHOOL', 'DIPLOMA', 'BACHELORS', 'MASTERS', 'DOCTORATE', 'OTHER')),
    field_of_study  TEXT,
    graduation_year SMALLINT
);
CREATE INDEX idx_resume_education ON resume_education (resume_id);

-- Who manages which job and who applied to it: hiring managers see only their own applicants' resumes.
CREATE TABLE job_ref (
    job_id            UUID PRIMARY KEY,
    hiring_manager_id UUID,
    source_version    BIGINT NOT NULL
);
CREATE INDEX idx_job_ref_manager ON job_ref (hiring_manager_id);

CREATE TABLE application_ref (
    application_id UUID PRIMARY KEY,
    job_id         UUID NOT NULL,
    candidate_id   UUID NOT NULL
);
CREATE INDEX idx_application_ref_candidate ON application_ref (candidate_id);

-- Remembers erased candidates, so a late upload or event cannot bring their data back.
CREATE TABLE erased_candidate (
    candidate_id UUID PRIMARY KEY,
    erased_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Files still to be deleted from the object store. Kept until the deletion succeeds, however long the
-- store is down.
CREATE TABLE file_deletion (
    id           UUID PRIMARY KEY,
    candidate_id UUID        NOT NULL,
    due_at       TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_file_deletion_due ON file_deletion (due_at);
