-- Read models built from ats-service and resume-service events. No personal data: candidates are opaque IDs.

CREATE TABLE job_profile (
    job_id               UUID PRIMARY KEY,
    title                VARCHAR(200) NOT NULL,
    description          TEXT         NOT NULL,
    required_skills      JSONB        NOT NULL,
    preferred_skills     JSONB        NOT NULL,
    min_years_experience INT          NOT NULL,
    status               VARCHAR(16)  NOT NULL,
    hiring_manager_id    UUID,
    source_version       BIGINT       NOT NULL
);

-- The candidate's newest readable resume. The Elasticsearch index is derived from this table.
CREATE TABLE candidate_profile (
    candidate_id            UUID PRIMARY KEY,
    resume_id               UUID   NOT NULL,
    readable                BOOLEAN NOT NULL,
    skills                  TEXT[] NOT NULL DEFAULT '{}',
    total_years_experience  NUMERIC(4, 1) NOT NULL DEFAULT 0,
    highest_education_level VARCHAR(16),
    job_titles              TEXT[] NOT NULL DEFAULT '{}',
    anonymized_text         TEXT   NOT NULL DEFAULT '',
    parser_version          VARCHAR(20)
);

-- One row per application, created when the candidate applies. due_at marks the row as waiting to be
-- scored; revision changes with every request, so a result based on outdated inputs is not saved.
CREATE TABLE match_score (
    application_id    UUID PRIMARY KEY,
    job_id            UUID        NOT NULL,
    candidate_id      UUID        NOT NULL,
    stage             VARCHAR(16) NOT NULL,
    applied_at        TIMESTAMPTZ NOT NULL,
    source_version    BIGINT      NOT NULL,
    status            VARCHAR(16) NOT NULL DEFAULT 'PENDING_RESUME'
        CHECK (status IN ('PENDING_RESUME', 'COMPUTED', 'STALE', 'FAILED')),
    total_score       NUMERIC(4, 1) CHECK (total_score BETWEEN 0 AND 100),
    below_threshold   BOOLEAN     NOT NULL DEFAULT FALSE,
    components        JSONB,
    explanation       TEXT[]      NOT NULL DEFAULT '{}',
    resume_id         UUID,
    job_version       BIGINT,
    algorithm_version VARCHAR(16),
    computed_at       TIMESTAMPTZ,
    due_at            TIMESTAMPTZ DEFAULT now(),
    revision          BIGINT      NOT NULL DEFAULT 0
);
CREATE INDEX idx_match_score_ranking ON match_score (job_id, total_score DESC);
CREATE INDEX idx_match_score_candidate ON match_score (candidate_id);
CREATE INDEX idx_match_score_due ON match_score (due_at) WHERE due_at IS NOT NULL;

-- job_id NULL holds the global default.
CREATE TABLE scoring_weights (
    job_id                  UUID UNIQUE NULLS NOT DISTINCT,
    required_skills_weight  NUMERIC(4, 3) NOT NULL CHECK (required_skills_weight >= 0),
    preferred_skills_weight NUMERIC(4, 3) NOT NULL CHECK (preferred_skills_weight >= 0),
    experience_weight       NUMERIC(4, 3) NOT NULL CHECK (experience_weight >= 0),
    text_relevance_weight   NUMERIC(4, 3) NOT NULL CHECK (text_relevance_weight >= 0),
    updated_by              UUID,
    updated_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CHECK (required_skills_weight + preferred_skills_weight + experience_weight + text_relevance_weight = 1)
);
INSERT INTO scoring_weights (job_id, required_skills_weight, preferred_skills_weight, experience_weight,
                             text_relevance_weight)
VALUES (NULL, 0.500, 0.150, 0.200, 0.150);

-- Candidates whose Elasticsearch document must be written, or removed when their profile is gone.
-- The revision doubles as the document version, so a delayed older write cannot win.
CREATE SEQUENCE index_revision;
CREATE TABLE index_task (
    candidate_id UUID PRIMARY KEY,
    revision     BIGINT      NOT NULL DEFAULT nextval('index_revision'),
    due_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_index_task_due ON index_task (due_at);

-- Remembered so that late events cannot bring an erased candidate back.
CREATE TABLE erased_candidate (
    candidate_id UUID PRIMARY KEY,
    erased_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
