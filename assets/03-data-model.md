# Data model

Each service owns its own database. Services never read another service's tables; they keep local copies (read models) built from events.

Conventions for every table:

- Primary keys are `UUID` (generated in the application, UUIDv7 for time ordering)
- `created_at` and `updated_at` are `TIMESTAMPTZ`, set by JPA auditing
- Enums are stored as `VARCHAR` with a `CHECK` constraint (readable, easy to migrate)
- Optimistic locking with a `version BIGINT` column on mutable aggregates
- Every service also has `outbox_events` and `processed_events` (shown once at the end)

---

## ats-service (`ats_db`)

```mermaid
erDiagram
    APP_USER ||--o{ JOB : "hiring manager of"
    JOB ||--o{ JOB_SKILL : requires
    JOB ||--o{ APPLICATION : receives
    CANDIDATE ||--o{ APPLICATION : submits
    APPLICATION ||--o{ STAGE_HISTORY : tracks
    APPLICATION ||--o{ NOTE : has
    APP_USER ||--o{ NOTE : writes

    APP_USER {
        uuid id PK "Keycloak subject"
        varchar email
        varchar display_name
        varchar role
    }
    JOB {
        uuid id PK
        varchar title
        varchar department
        varchar location
        varchar employment_type
        text description
        int min_years_experience
        varchar status
        uuid hiring_manager_id "Keycloak subject, no FK"
        uuid created_by FK
        timestamptz published_at
        bigint version
    }
    JOB_SKILL {
        uuid id PK
        uuid job_id FK
        varchar skill_name "normalized"
        varchar requirement "REQUIRED or PREFERRED"
        smallint importance "1 to 5"
    }
    CANDIDATE {
        uuid id PK
        varchar first_name
        varchar last_name
        varchar email UK
        varchar phone
        varchar location
        varchar linkedin_url
        varchar source
        uuid latest_resume_id
        varchar resume_status
        boolean consent_given
        timestamptz last_activity_at
    }
    APPLICATION {
        uuid id PK
        uuid job_id FK
        uuid candidate_id FK
        uuid resume_id
        varchar stage
        varchar rejection_reason
        timestamptz applied_at
        bigint version
    }
    STAGE_HISTORY {
        uuid id PK
        uuid application_id FK
        varchar from_stage
        varchar to_stage
        uuid changed_by FK
        varchar reason
        timestamptz changed_at
    }
    NOTE {
        uuid id PK
        uuid application_id FK
        uuid author_id FK
        text body
        timestamptz created_at
    }
```

### Key constraints and enums

| Table | Rule |
|-------|------|
| `job.status` | `DRAFT`, `OPEN`, `CLOSED` |
| `job.employment_type` | `FULL_TIME`, `PART_TIME`, `CONTRACT`, `INTERNSHIP` |
| `job_skill` | `UNIQUE (job_id, skill_name)` |
| `candidate.email` | `UNIQUE`, stored lowercase |
| `candidate.source` | `REFERRAL`, `LINKEDIN`, `CAREERS_PAGE`, `AGENCY`, `OTHER` |
| `application` | `UNIQUE (job_id, candidate_id)`; a candidate applies to a job once |
| `application.stage` | `APPLIED`, `SCREENING`, `INTERVIEW`, `OFFER`, `HIRED`, `REJECTED`, `WITHDRAWN` |

`app_user` is a local copy of Keycloak users: every write refreshes the caller's row from their token. `job.hiring_manager_id` has no foreign key because a manager can be assigned before they first sign in. Job skills must exist in the skill taxonomy, since resume parsing only extracts taxonomy skills.

### Allowed stage transitions

```mermaid
stateDiagram-v2
    [*] --> APPLIED
    APPLIED --> SCREENING
    SCREENING --> INTERVIEW
    INTERVIEW --> OFFER
    OFFER --> HIRED
    APPLIED --> REJECTED
    SCREENING --> REJECTED
    INTERVIEW --> REJECTED
    OFFER --> REJECTED
    APPLIED --> WITHDRAWN
    SCREENING --> WITHDRAWN
    INTERVIEW --> WITHDRAWN
    OFFER --> WITHDRAWN
    HIRED --> [*]
    REJECTED --> [*]
    WITHDRAWN --> [*]
```

Enforced in the domain (`Application.moveTo(stage, actor, reason)`), not in the controller. `REJECTED` requires a reason. Only the job's own hiring manager or an `ADMIN` can move to `OFFER` or `HIRED`.

### Indexes

- `application (job_id, stage)` for pipeline views
- `application (candidate_id)`
- `stage_history (application_id, changed_at)`
- `job (status, hiring_manager_id)`

`privacy_link` holds one row per candidate with a valid privacy link: `candidate_id` (PK), `token_hash` (the token itself is not stored), `created_by`, `expires_at`.

---

## resume-service (`resume_db`)

```mermaid
erDiagram
    RESUME ||--o| PARSED_RESUME : produces
    PARSED_RESUME ||--o{ RESUME_SKILL : lists
    PARSED_RESUME ||--o{ RESUME_EXPERIENCE : lists
    PARSED_RESUME ||--o{ RESUME_EDUCATION : lists

    RESUME {
        uuid id PK
        uuid candidate_id
        varchar storage_key "MinIO object key"
        varchar original_filename
        varchar content_type
        bigint size_bytes
        char sha256 "dedupe"
        varchar status
        int parse_attempts
        timestamptz next_attempt_at "when a waiting resume is due"
        text error_message
        uuid uploaded_by
        timestamptz uploaded_at
        timestamptz parsed_at
    }
    PARSED_RESUME {
        uuid resume_id PK, FK
        text raw_text
        text anonymized_text "contact details stripped"
        text_array anonymized_job_titles
        numeric total_years_experience
        varchar highest_education_level
        varchar parser_version
    }
    RESUME_SKILL {
        uuid id PK
        uuid resume_id FK
        varchar skill_name "normalized"
        numeric confidence "0 to 1"
        varchar source_section
        int mention_count
    }
    RESUME_EXPERIENCE {
        uuid id PK
        uuid resume_id FK
        varchar company
        varchar title
        date start_date
        date end_date "null = current"
    }
    RESUME_EDUCATION {
        uuid id PK
        uuid resume_id FK
        varchar institution
        varchar degree
        varchar level
        varchar field_of_study
        smallint graduation_year
    }
```

| Table | Rule |
|-------|------|
| `resume.status` | `UPLOADED`, `PARSING`, `PARSED`, `FAILED` |
| `resume.content_type` | `application/pdf` or DOCX MIME type only; max 5 MB |
| `resume` | `UNIQUE (candidate_id, sha256)` so re-uploading the same file is a no-op |
| `resume_education.level` | `HIGH_SCHOOL`, `DIPLOMA`, `BACHELORS`, `MASTERS`, `DOCTORATE`, `OTHER` |
| `resume_skill` | `UNIQUE (resume_id, skill_name)` |

`POST /resumes/{id}/reparse` parses the stored file again, for example when `parser_version` changes.

`resume.trace_id` and `match_score.trace_id` (matching) keep the ID of the request that queued the work.

Supporting tables:

| Table | Purpose |
|-------|---------|
| `job_ref`, `application_ref` | Copied from ATS events; decide which resumes a hiring manager may see |
| `interview_ref` | Copied from interview events; decides which resumes an interviewer may see |
| `erased_candidate` | Candidate IDs that were erased, so a late upload cannot bring the data back |
| `file_deletion` | Files still to be deleted from the object store, kept until the deletion succeeds |

---

## matching-service (`matching_db` + Elasticsearch)

```mermaid
erDiagram
    JOB_PROFILE ||--o{ MATCH_SCORE : "scored against"
    JOB_PROFILE ||--o| SCORING_WEIGHTS : overrides
    CANDIDATE_PROFILE ||--o{ MATCH_SCORE : "scored with"

    JOB_PROFILE {
        uuid job_id PK
        varchar title
        text description
        jsonb required_skills "name + importance"
        jsonb preferred_skills
        int min_years_experience
        varchar status
        uuid hiring_manager_id "for data-level access"
        bigint source_version
    }
    CANDIDATE_PROFILE {
        uuid candidate_id PK
        uuid resume_id "newest readable resume"
        boolean readable
        text_array skills
        numeric total_years_experience
        varchar highest_education_level "not scored"
        text_array job_titles
        text anonymized_text
        varchar parser_version
    }
    MATCH_SCORE {
        uuid application_id PK
        uuid job_id
        uuid candidate_id
        varchar stage
        timestamptz applied_at
        bigint source_version
        varchar status
        numeric total_score "0 to 100"
        boolean below_threshold
        jsonb components
        text_array explanation
        uuid resume_id "input of the score"
        bigint job_version "input of the score"
        varchar algorithm_version
        timestamptz computed_at
        timestamptz due_at "queue; null = up to date"
        bigint revision "outdated results are not saved"
    }
    SCORING_WEIGHTS {
        uuid job_id UK "null = global default"
        numeric required_skills_weight
        numeric preferred_skills_weight
        numeric experience_weight
        numeric text_relevance_weight
        uuid updated_by
    }
```

| Table | Rule |
|-------|------|
| `match_score.status` | `PENDING_RESUME`, `COMPUTED`, `STALE`, `FAILED` |
| `scoring_weights` | Weights must sum to 1.0 (checked in the domain and with a `CHECK` constraint); `UNIQUE (job_id)` |
| `match_score` | One row per application, created when the candidate applies; index on `(job_id, total_score DESC)` for the ranking query |
| `index_task` | Candidates whose Elasticsearch document still has to be written or removed |
| `erased_candidate` | Erased candidate IDs, so late events cannot bring the data back |

Example `components` and `explanation`:

```json
{
  "components": {
    "requiredSkills":  { "score": 0.80, "weight": 0.50, "matched": ["java", "spring boot", "postgresql", "kafka"], "missing": ["kubernetes"] },
    "preferredSkills": { "score": 0.50, "weight": 0.15, "matched": ["docker"], "missing": ["aws"] },
    "experience":      { "score": 1.00, "weight": 0.20, "candidateYears": 6.5, "requiredYears": 5 },
    "textRelevance":   { "score": 0.72, "weight": 0.15, "matchedTerms": 9, "totalTerms": 25 }
  },
  "explanation": [
    "Matches 4 of 5 required skills (missing: kubernetes).",
    "Has 6.5 years of experience; the role asks for 5.",
    "Matches 1 of 2 preferred skills (missing: aws).",
    "Resume text is a strong fit for the job description (9 of 25 key terms)."
  ]
}
```

### Elasticsearch index: `candidate_profiles`

Contains **no personal identifiers**. One document per candidate, from the newest readable resume. The name is an alias of `candidate_profiles_v1`.

```json
{
  "mappings": {
    "properties": {
      "resumeId":               { "type": "keyword" },
      "candidateId":            { "type": "keyword" },
      "skills":                 { "type": "keyword" },
      "totalYearsExperience":   { "type": "float" },
      "highestEducationLevel":  { "type": "keyword" },
      "jobTitles":              { "type": "text" },
      "anonymizedText":         { "type": "text", "analyzer": "english" },
      "parserVersion":          { "type": "keyword" },
      "revision":               { "type": "long" }
    }
  }
}
```

`candidateId` is an opaque UUID used only to join results back to applications.

---

## evaluation-service (`evaluation_db`)

```mermaid
erDiagram
    SCORECARD_TEMPLATE ||--|{ TEMPLATE_COMPETENCY : defines
    SCORECARD_TEMPLATE ||--o{ SCORECARD : "used by"
    APPLICATION_REF ||--o{ INTERVIEW : has
    INTERVIEW ||--|| SCORECARD : produces
    SCORECARD ||--o{ SCORECARD_RATING : contains
    TEMPLATE_COMPETENCY ||--o{ SCORECARD_RATING : "rated in"

    SCORECARD_TEMPLATE {
        uuid id PK
        uuid job_id
        int version "unique per job"
        varchar name
        uuid created_by
        timestamptz created_at
    }
    TEMPLATE_COMPETENCY {
        uuid id PK
        uuid template_id FK
        varchar name
        text description
        text rating_guide "what 1-4 means"
        numeric weight
        int display_order
    }
    APPLICATION_REF {
        uuid application_id PK
        uuid job_id
        uuid candidate_id
        uuid resume_id
        varchar stage
        bigint source_version
    }
    INTERVIEW {
        uuid id PK
        uuid application_id FK
        uuid interviewer_id
        varchar interview_type
        timestamptz scheduled_at
        varchar status
        uuid created_by
        timestamptz created_at
    }
    SCORECARD {
        uuid id PK
        uuid interview_id FK, UK
        uuid template_id FK
        varchar status
        varchar recommendation
        text summary
        numeric score "1 to 4, set on submit"
        timestamptz submitted_at
        bigint version
    }
    SCORECARD_RATING {
        uuid scorecard_id PK, FK
        uuid competency_id PK, FK
        smallint rating "1 to 4"
        text evidence
    }
```

| Table | Rule |
|-------|------|
| `scorecard_template` | Never changed after saving. Replacing a template adds a version; a scorecard keeps the version it started with. Old versions no scorecard uses are removed |
| `template_competency` | Weights within a template sum to 1.0; names are unique (both checked in code) |
| `interview.interview_type` | `PHONE_SCREEN`, `TECHNICAL`, `SYSTEM_DESIGN`, `BEHAVIORAL`, `HIRING_MANAGER` |
| `interview.status` | `SCHEDULED`, `COMPLETED` (scorecard submitted), `CANCELLED` |
| `scorecard.status` | `DRAFT`, `SUBMITTED` (submitted scorecards are immutable, and complete by a `CHECK`) |
| `scorecard.recommendation` | `STRONG_NO`, `NO`, `YES`, `STRONG_YES` (no neutral option on purpose) |
| `scorecard_rating` | One rating per competency, 1 to 4 |

Supporting tables: `job_ref` (who manages a job) and `erased_candidate` (so late events cannot bring the data back). There is no summary table: the summary is calculated from the submitted scorecards when it is read, so it cannot be out of date.

Aggregation rules are in [Matching and scorecards](05-matching-and-scorecards.md#scorecard-aggregation).

---

## Shared tables (every service)

```sql
CREATE TABLE outbox_events (
    id             UUID PRIMARY KEY,
    aggregate_type VARCHAR(64)  NOT NULL,
    aggregate_id   UUID         NOT NULL,
    event_type     VARCHAR(128) NOT NULL,
    event_version  INT          NOT NULL,
    payload        JSONB        NOT NULL,
    trace_id       VARCHAR(64),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at   TIMESTAMPTZ
);
CREATE INDEX idx_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;

CREATE TABLE processed_events (
    event_id     UUID PRIMARY KEY,
    event_type   VARCHAR(128) NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
```

## Skill taxonomy

Lives in the `common` module as `skills-taxonomy.json` so `ats-service` (job skills) and `resume-service` (extraction) normalize skills the same way:

```json
[
  { "name": "spring boot", "category": "framework", "aliases": ["springboot", "spring-boot"] },
  { "name": "postgresql",  "category": "database",  "aliases": ["postgres", "psql", "pgsql"] },
  { "name": "kubernetes",  "category": "devops",    "aliases": ["k8s"] }
]
```

Start with about 200 common tech skills. Move it into a database table managed by `ADMIN` in a later phase if needed.
