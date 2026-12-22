-- Jobs, candidates, applications and the hiring pipeline.

-- Local directory of people who have called this service, refreshed from their token on every write.
CREATE TABLE app_user (
    id           UUID PRIMARY KEY, -- Keycloak subject
    email        VARCHAR(320),
    display_name VARCHAR(255) NOT NULL,
    role         VARCHAR(32)  NOT NULL
        CHECK (role IN ('ADMIN', 'RECRUITER', 'HIRING_MANAGER', 'INTERVIEWER')),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE job (
    id                   UUID PRIMARY KEY,
    title                VARCHAR(200) NOT NULL,
    department           VARCHAR(100),
    location             VARCHAR(200),
    employment_type      VARCHAR(32)  NOT NULL
        CHECK (employment_type IN ('FULL_TIME', 'PART_TIME', 'CONTRACT', 'INTERNSHIP')),
    description          TEXT         NOT NULL,
    min_years_experience INT          NOT NULL CHECK (min_years_experience BETWEEN 0 AND 50),
    status               VARCHAR(16)  NOT NULL CHECK (status IN ('DRAFT', 'OPEN', 'CLOSED')),
    -- No foreign key: a hiring manager can be assigned before they first sign in.
    hiring_manager_id    UUID,
    created_by           UUID         NOT NULL REFERENCES app_user (id),
    published_at         TIMESTAMPTZ,
    created_at           TIMESTAMPTZ  NOT NULL,
    updated_at           TIMESTAMPTZ  NOT NULL,
    version              BIGINT       NOT NULL
);
CREATE INDEX idx_job_status_manager ON job (status, hiring_manager_id);

CREATE TABLE job_skill (
    id          UUID PRIMARY KEY,
    job_id      UUID         NOT NULL REFERENCES job (id) ON DELETE CASCADE,
    skill_name  VARCHAR(100) NOT NULL,
    requirement VARCHAR(16)  NOT NULL CHECK (requirement IN ('REQUIRED', 'PREFERRED')),
    importance  SMALLINT     NOT NULL CHECK (importance BETWEEN 1 AND 5),
    CONSTRAINT uq_job_skill UNIQUE (job_id, skill_name)
);

CREATE TABLE candidate (
    id               UUID PRIMARY KEY,
    first_name       VARCHAR(100) NOT NULL,
    last_name        VARCHAR(100) NOT NULL,
    email            VARCHAR(320) NOT NULL CHECK (email = lower(email)),
    phone            VARCHAR(40),
    location         VARCHAR(200),
    linkedin_url     VARCHAR(500),
    source           VARCHAR(32)  NOT NULL
        CHECK (source IN ('REFERRAL', 'LINKEDIN', 'CAREERS_PAGE', 'AGENCY', 'OTHER')),
    latest_resume_id UUID,
    resume_status    VARCHAR(16)
        CHECK (resume_status IN ('UPLOADED', 'PARSING', 'PARSED', 'FAILED')),
    consent_given    BOOLEAN      NOT NULL,
    last_activity_at TIMESTAMPTZ  NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL,
    updated_at       TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_candidate_email UNIQUE (email)
);

CREATE TABLE application (
    id               UUID PRIMARY KEY,
    job_id           UUID        NOT NULL REFERENCES job (id),
    -- Erasing a candidate removes their applications, history and notes.
    candidate_id     UUID        NOT NULL REFERENCES candidate (id) ON DELETE CASCADE,
    resume_id        UUID,
    stage            VARCHAR(16) NOT NULL
        CHECK (stage IN ('APPLIED', 'SCREENING', 'INTERVIEW', 'OFFER', 'HIRED', 'REJECTED', 'WITHDRAWN')),
    rejection_reason VARCHAR(500),
    applied_at       TIMESTAMPTZ NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL,
    version          BIGINT      NOT NULL,
    CONSTRAINT uq_application_job_candidate UNIQUE (job_id, candidate_id),
    CONSTRAINT ck_application_rejection_reason CHECK (stage <> 'REJECTED' OR rejection_reason IS NOT NULL)
);
CREATE INDEX idx_application_job_stage ON application (job_id, stage);
CREATE INDEX idx_application_candidate ON application (candidate_id);

CREATE TABLE stage_history (
    id             UUID PRIMARY KEY,
    application_id UUID        NOT NULL REFERENCES application (id) ON DELETE CASCADE,
    from_stage     VARCHAR(16), -- null for the initial APPLIED entry
    to_stage       VARCHAR(16) NOT NULL,
    changed_by     UUID        NOT NULL REFERENCES app_user (id),
    reason         VARCHAR(500),
    changed_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_stage_history_application ON stage_history (application_id, changed_at);

CREATE TABLE note (
    id             UUID PRIMARY KEY,
    application_id UUID        NOT NULL REFERENCES application (id) ON DELETE CASCADE,
    author_id      UUID        NOT NULL REFERENCES app_user (id),
    body           TEXT        NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_note_application ON note (application_id, created_at);
