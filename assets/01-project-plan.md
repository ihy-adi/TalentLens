# Project plan

## Goal

Build a production-style Java backend that lets recruiters post jobs, collect applications, parse resumes automatically, see a ranked and explainable shortlist, and make the final decision using structured interview feedback.

The system **recommends**. Humans **decide**.

## Users and roles

| Role | Can do |
|------|--------|
| `ADMIN` | Manage users, roles, skill taxonomy, scoring weight defaults |
| `RECRUITER` | Create jobs, manage candidates and applications, move pipeline stages, view rankings |
| `HIRING_MANAGER` | View jobs they own, view rankings and scorecards, make hire/reject decisions |
| `INTERVIEWER` | See assigned interviews, submit scorecards (blind until submitted) |

## Scope

### In scope (v1)

- Job postings with required and preferred skills
- Candidates, applications and a fixed pipeline: `APPLIED → SCREENING → INTERVIEW → OFFER → HIRED`, plus `REJECTED` and `WITHDRAWN`
- Stage history (who moved what, when, why) and recruiter notes
- Resume upload (PDF, DOCX), text extraction, skill/experience/education extraction
- Candidate-to-job match score (0–100) with a per-component breakdown and plain-language explanation
- Ranked candidate list per job, with filters
- Scorecard templates per job, interviews, blind scorecard submission, aggregated summary
- Authentication and role-based authorization
- OpenAPI docs, Docker Compose environment, automated tests

### Out of scope (v1)

- Frontend UI (APIs only; Swagger UI and Postman are the "client")
- Interview calendar scheduling, email/Slack notifications (good v2 candidates)
- Coding assessments
- ML-trained ranking models (v1 uses a transparent weighted formula)
- Multi-tenancy (one company per deployment)

## Phases and milestones

Each phase ends with something runnable and demoable.

> **Numbering:** the git history counts from 1, so commit "phase 1" is Phase 0 below, "phase 2" is Phase 1 (ATS core), "phase 3" is Phase 2 (resume parsing), and so on.

| Plan phase | Git phase | Status |
|------------|-----------|--------|
| 0: foundations | 1 | Done |
| 1: ATS core | 2 | Done |
| 2: resume parsing | 3 | In progress |
| 3: matching and ranking | 4 | Not started |
| 4: scorecards | 5 | Not started |
| 5: hardening and polish | 6 | Not started |

### Phase 0: foundations

- Maven multi-module skeleton (parent POM, `common` module, one module per service)
- `docker-compose.yml`: PostgreSQL, Kafka (KRaft mode), Elasticsearch, MinIO, Keycloak
- Keycloak realm export with the four roles and test users
- Shared libraries: error format, event envelope, outbox publisher, security config
- GitHub Actions CI: build, unit tests, integration tests with Testcontainers

**Done when:** `docker compose up` starts the infrastructure and every service starts with a health endpoint returning `UP`.

### Phase 1: ATS core (`ats-service`)

- Jobs CRUD with skills, publish/close lifecycle
- Candidates CRUD with duplicate detection by email
- Applications, pipeline stage transitions with validation, stage history, notes
- Outbox events: `JobPublished`, `JobUpdated`, `ApplicationSubmitted`, `ApplicationStageChanged`

**Done when:** a recruiter can create a job, add a candidate, apply them and move them through the pipeline via Swagger UI.

### Phase 2: resume parsing (`resume-service`)

- Upload endpoint, file validation (type, size, checksum), storage in MinIO
- Async parsing: Apache Tika for text, section detection, skill extraction against the taxonomy, years of experience estimate
- Events: `ResumeUploaded`, `ResumeParsed`, `ResumeParsingFailed`

**Done when:** uploading a sample resume produces a structured profile with skills and experience within a few seconds.

### Phase 3: matching and ranking (`matching-service`)

- Consume job and resume events to build read models
- Index anonymized candidate profiles in Elasticsearch
- Compute match scores on `ApplicationSubmitted`, `ResumeParsed` and `JobUpdated`
- Ranked list endpoint with breakdown and explanation; recompute on demand
- Configurable weights (global default plus per-job override)

**Done when:** for a job with 10 seeded applicants, the ranking endpoint returns a sorted list where every score can be explained component by component.

### Phase 4: scorecards (`evaluation-service`)

- Scorecard templates with weighted competencies per job
- Interviews linked to applications and interviewers
- Draft/submit scorecards, blind visibility rule
- Aggregated evaluation summary per application, including a disagreement flag

**Done when:** three interviewers submit scorecards and the hiring manager sees an aggregated summary next to the match score.

### Phase 5: hardening and polish

- API gateway (single entry point, JWT validation, rate limiting)
- Observability: Actuator, Micrometer metrics, structured JSON logs, trace IDs across Kafka
- Seed data script and an end-to-end demo walkthrough
- Data retention job (delete candidate data after a configurable period) and a "delete my data" endpoint
- README with architecture diagram and how to run

**Done when:** a new developer can clone, run one command and follow the demo script end to end.

## Definition of done (every feature)

- Endpoint documented in OpenAPI with examples
- Input validation with clear error responses
- Authorization rule tested (allowed and forbidden roles)
- Unit tests for domain logic; integration test with Testcontainers for the happy path
- Database change shipped as a Flyway migration
- Events published through the outbox, consumers idempotent

## Risks and mitigations

| Risk | Mitigation |
|------|------------|
| Resume parsing quality varies wildly across formats | Start with a narrow, well-tested skill taxonomy; store raw text so parsing can be re-run when the parser improves (`parser_version`) |
| Ranking feels like a black box or introduces bias | Transparent weighted formula, explanation stored with every score, protected attributes never indexed or scored |
| Microservices overhead slows progress | Shared `common` module, one Postgres instance with a database per service, build services in phase order |
| Event ordering and duplicates | Outbox pattern, event IDs, idempotent consumers, partition by aggregate ID |
| Personal data exposure | Encryption in transit, least-privilege roles, retention policy, audit of stage changes |

## Open questions

- Do you want to deploy beyond local (for example AWS ECS or a Kubernetes cluster), or is Docker Compose enough?
- Should candidates be able to apply through a public endpoint, or are they always entered by recruiters?
- Would you rather start as a single modular monolith and split later? See the decision in [Architecture](02-architecture.md#key-decisions).
