-- Copies of facts owned by ats-service, kept current by its events.
CREATE TABLE job_ref (
    job_id            UUID PRIMARY KEY,
    hiring_manager_id UUID,
    source_version    BIGINT NOT NULL
);

CREATE TABLE application_ref (
    application_id UUID PRIMARY KEY,
    job_id         UUID        NOT NULL,
    candidate_id   UUID        NOT NULL,
    resume_id      UUID,
    stage          VARCHAR(20) NOT NULL,
    source_version BIGINT      NOT NULL
);

CREATE INDEX idx_application_ref_candidate ON application_ref (candidate_id);
CREATE INDEX idx_application_ref_job ON application_ref (job_id);

-- Late events must not bring an erased candidate back.
CREATE TABLE erased_candidate (
    candidate_id UUID PRIMARY KEY
);

-- Templates never change once saved: a new version is added, and scorecards keep the one they started with.
CREATE TABLE scorecard_template (
    id         UUID PRIMARY KEY,
    job_id     UUID         NOT NULL,
    version    INT          NOT NULL,
    name       VARCHAR(200) NOT NULL,
    created_by UUID         NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_template_version UNIQUE (job_id, version)
);

CREATE TABLE template_competency (
    id            UUID PRIMARY KEY,
    template_id   UUID          NOT NULL REFERENCES scorecard_template (id) ON DELETE CASCADE,
    name          VARCHAR(100)  NOT NULL,
    description   TEXT,
    rating_guide  TEXT,
    weight        NUMERIC(4, 3) NOT NULL CHECK (weight > 0 AND weight <= 1),
    display_order INT           NOT NULL,
    CONSTRAINT uq_competency_order UNIQUE (template_id, display_order)
);

CREATE TABLE interview (
    id             UUID PRIMARY KEY,
    application_id UUID        NOT NULL REFERENCES application_ref (application_id) ON DELETE CASCADE,
    interviewer_id UUID        NOT NULL,
    interview_type VARCHAR(20) NOT NULL
        CHECK (interview_type IN ('PHONE_SCREEN', 'TECHNICAL', 'SYSTEM_DESIGN', 'BEHAVIORAL', 'HIRING_MANAGER')),
    scheduled_at   TIMESTAMPTZ NOT NULL,
    status         VARCHAR(20) NOT NULL DEFAULT 'SCHEDULED'
        CHECK (status IN ('SCHEDULED', 'COMPLETED', 'CANCELLED')),
    created_by     UUID        NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_interview_application ON interview (application_id);
CREATE INDEX idx_interview_interviewer ON interview (interviewer_id, scheduled_at);

CREATE TABLE scorecard (
    id             UUID PRIMARY KEY,
    interview_id   UUID        NOT NULL UNIQUE REFERENCES interview (id) ON DELETE CASCADE,
    template_id    UUID        NOT NULL REFERENCES scorecard_template (id),
    status         VARCHAR(20) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'SUBMITTED')),
    recommendation VARCHAR(20) CHECK (recommendation IN ('STRONG_NO', 'NO', 'YES', 'STRONG_YES')),
    summary        TEXT,
    score          NUMERIC(4, 3) CHECK (score BETWEEN 1 AND 4),
    submitted_at   TIMESTAMPTZ,
    version        BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT ck_submitted_is_complete CHECK (
        status = 'DRAFT' OR (recommendation IS NOT NULL AND score IS NOT NULL AND submitted_at IS NOT NULL))
);

CREATE INDEX idx_scorecard_template ON scorecard (template_id);

CREATE TABLE scorecard_rating (
    scorecard_id  UUID     NOT NULL REFERENCES scorecard (id) ON DELETE CASCADE,
    competency_id UUID     NOT NULL REFERENCES template_competency (id),
    rating        SMALLINT NOT NULL CHECK (rating BETWEEN 1 AND 4),
    evidence      TEXT,
    PRIMARY KEY (scorecard_id, competency_id)
);
