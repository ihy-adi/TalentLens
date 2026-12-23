# Architecture

## System overview

```mermaid
flowchart LR
    client[API client<br/>Swagger UI / Postman]
    kc[Keycloak<br/>identity provider]
    gw[api-gateway<br/>Spring Cloud Gateway]

    subgraph services[Spring Boot services]
        ats[ats-service<br/>jobs, candidates,<br/>applications, pipeline]
        res[resume-service<br/>upload and parsing]
        mat[matching-service<br/>scoring and ranking]
        eva[evaluation-service<br/>interviews and scorecards]
    end

    kafka[(Kafka)]
    pg[(PostgreSQL<br/>one database per service)]
    es[(Elasticsearch)]
    minio[(MinIO<br/>resume files)]

    client -->|login| kc
    client -->|JWT| gw
    gw --> ats & res & mat & eva

    ats & res & mat & eva --> pg
    res --> minio
    mat --> es

    ats -- events --> kafka
    res -- events --> kafka
    eva -- events --> kafka
    kafka -- events --> mat
    kafka -- events --> eva
```

## Services

| Service | Responsibility | Owns data | Publishes | Consumes |
|---------|---------------|-----------|-----------|----------|
| `api-gateway` | Single entry point, JWT validation, routing, rate limiting, CORS | None | None | None |
| `ats-service` | Jobs, job skills, candidates, applications, pipeline stages, notes | `ats_db` | `JobPublished`, `JobUpdated`, `JobClosed`, `CandidateCreated`, `CandidateDeleted`, `ApplicationSubmitted`, `ApplicationStageChanged` | `ResumeUploaded`, `ResumeParsed`, `ResumeParsingFailed` (to show parse status); uploads, `InterviewScheduled`, `InterviewCancelled` and `ScorecardSubmitted` (as activity) |
| `resume-service` | File upload, storage, text extraction, structured profile extraction | `resume_db`, MinIO bucket | `ResumeUploaded`, `ResumeParsed`, `ResumeParsingFailed` | `CandidateDeleted` (erasure), `JobPublished`, `JobUpdated`, `JobClosed`, `ApplicationSubmitted`, `InterviewScheduled`, `InterviewCancelled` (who may see which resume) |
| `matching-service` | Anonymized candidate profiles, job requirement profiles, match scores, rankings | `matching_db`, Elasticsearch index | `MatchScoreComputed` | `JobPublished`, `JobUpdated`, `JobClosed`, `ApplicationSubmitted`, `ApplicationStageChanged`, `ResumeParsed`, `ResumeParsingFailed`, `CandidateDeleted` |
| `evaluation-service` | Scorecard templates, interviews, scorecards, aggregated summaries | `evaluation_db` | `InterviewScheduled`, `InterviewCancelled`, `ScorecardSubmitted`, `EvaluationSummaryUpdated` | `JobPublished`, `JobUpdated`, `JobClosed`, `ApplicationSubmitted`, `ApplicationStageChanged` (to validate interviews and access), `CandidateDeleted` |

## Tech stack

| Concern | Choice | Why |
|---------|--------|-----|
| Language | Java 21 | LTS, records, pattern matching, virtual threads |
| Framework | Spring Boot 4.x (fall back to 3.5.x if a library lags) | Industry standard, huge ecosystem |
| Build | Maven multi-module | Already installed; one parent POM keeps versions aligned |
| Persistence | Spring Data JPA + Hibernate, PostgreSQL 17 | Relational data with strong constraints |
| Migrations | Flyway | Versioned, reviewable schema changes |
| Mapping | MapStruct | Compile-time DTO ↔ entity mapping |
| Messaging | Apache Kafka (KRaft) + Spring Kafka | Durable event log, replay to rebuild read models |
| Search | Elasticsearch 9.x + Elasticsearch Java client | Full-text relevance and fast filtered ranking |
| File storage | MinIO (S3-compatible) + AWS SDK v2 | Same code works against real S3 later |
| Resume parsing | Apache Tika (text), custom rules + skill taxonomy, optional Apache OpenNLP | No external API dependency; deterministic and testable |
| Auth | Keycloak (OIDC) + Spring Security OAuth2 resource server | Real-world auth without writing an identity server |
| Gateway | Spring Cloud Gateway | Routing, JWT relay, rate limiting |
| Resilience | Resilience4j | Retries and circuit breakers for MinIO and Elasticsearch |
| API docs | springdoc-openapi | Swagger UI per service, aggregated at the gateway |
| Testing | JUnit 5, AssertJ, Mockito, Testcontainers, Spring REST Docs or RestAssured | Real Postgres/Kafka/ES in integration tests |
| Observability | Spring Boot Actuator, Micrometer, OpenTelemetry tracing, JSON logs | Trace a request across services and Kafka |
| Local infra | Docker Compose | One command to run everything |
| CI | GitHub Actions | Build and test on every push |

## Repository layout

```text
backend-proj/
├── assets/                     # these planning docs
├── pom.xml                     # parent POM (versions, plugins)
├── docker-compose.yml
├── infra/
│   ├── keycloak/realm-export.json
│   ├── postgres/init.sh       # creates ats_db, resume_db, matching_db, evaluation_db
│   └── seed/                   # sample jobs, candidates, resumes
├── common/                     # shared library (not a service)
│   ├── error/                  # ProblemDetail helpers, exception handlers
│   ├── events/                 # event envelope, event type records
│   ├── outbox/                 # transactional outbox entity + relay
│   ├── security/               # JWT role converter, shared security config
│   └── skills/                 # skill taxonomy loader + normalizer
├── api-gateway/
├── ats-service/
├── resume-service/
├── matching-service/
└── evaluation-service/
```

Each service follows the same package layout:

```text
com.talentlens.<service>/
├── api/            # controllers, request/response DTOs
├── domain/         # entities, value objects, domain services, rules
├── application/    # use cases, transactions, orchestration
├── infrastructure/ # repositories, Kafka, external clients
└── config/
```

## Key flows

### 1. Candidate applies and gets scored

```mermaid
sequenceDiagram
    actor R as Recruiter
    participant ATS as ats-service
    participant RES as resume-service
    participant K as Kafka
    participant MAT as matching-service
    participant ES as Elasticsearch

    R->>ATS: POST /candidates
    R->>RES: POST /resumes (file, candidateId)
    RES->>RES: store file in MinIO, status=UPLOADED
    RES-->>K: ResumeUploaded
    RES->>RES: async parse (Tika + extraction)
    RES-->>K: ResumeParsed (skills, years, education)
    K-->>MAT: ResumeParsed
    MAT->>ES: upsert anonymized candidate profile

    R->>ATS: POST /applications (jobId, candidateId, resumeId)
    ATS-->>K: ApplicationSubmitted
    K-->>MAT: ApplicationSubmitted
    MAT->>ES: count key terms (job vs profile)
    MAT->>MAT: compute weighted score + explanation
    MAT-->>K: MatchScoreComputed

    R->>MAT: GET /jobs/{jobId}/rankings
    MAT-->>R: ranked list with breakdowns
```

If `ApplicationSubmitted` arrives before `ResumeParsed`, the matching service stores the score as `PENDING_RESUME` and computes it when the resume event arrives. Event order does not matter.

`matching_db` is the source of truth. The Elasticsearch index is derived from it and is rebuilt automatically when it is missing or newer than the database.

### 2. Interview feedback

```mermaid
sequenceDiagram
    actor HM as Hiring manager
    actor I as Interviewer
    participant EVA as evaluation-service
    participant K as Kafka
    participant RES as resume-service

    HM->>EVA: POST /jobs/{jobId}/scorecard-template
    HM->>EVA: POST /interviews (applicationId, interviewerId, type)
    EVA-->>K: InterviewScheduled
    K-->>RES: interviewer may read the resume
    I->>EVA: PUT /scorecards/{id} (draft ratings)
    I->>EVA: POST /scorecards/{id}/submit
    EVA-->>K: ScorecardSubmitted, EvaluationSummaryUpdated
    HM->>EVA: GET /applications/{id}/summary (calculated from the submitted scorecards)
```

### 3. Job requirements change

`JobUpdated` → matching-service updates its job profile → recomputes scores for all active applications on that job (batched) → rankings reflect the new requirements.

## Cross-cutting concerns

### Reliable events: transactional outbox

Services never publish to Kafka directly inside business logic. Instead:

1. In the same database transaction as the business change, insert a row into `outbox_events`.
2. A scheduled relay (every 500 ms) reads unpublished rows, publishes to Kafka, marks them published.
3. Consumers record processed `event_id`s in `processed_events` and skip duplicates.

Sent events are removed after 7 days, and processed event IDs after 30, which is longer than Kafka keeps messages (7 days).

This guarantees no lost events and no "event published but transaction rolled back."

### Event envelope

```json
{
  "eventId": "6f1c...",
  "eventType": "ApplicationSubmitted",
  "eventVersion": 1,
  "occurredAt": "2026-12-17T10:15:30Z",
  "aggregateId": "a3e9...",
  "traceId": "4bf92f3577b34da6",
  "payload": { }
}
```

Topics are named per aggregate: `ats.job`, `ats.application`, `ats.candidate`, `resume.resume`, `matching.score`, `evaluation.interview`, `evaluation.scorecard`. The Kafka key is the aggregate ID so events for one aggregate stay ordered.

### Security

- Keycloak issues JWTs; realm roles map to `ADMIN`, `RECRUITER`, `HIRING_MANAGER`, `INTERVIEWER`.
- The gateway validates tokens; each service also validates (defense in depth) and enforces method-level rules with `@PreAuthorize`.
- Data-level rules live in the service layer, for example a hiring manager sees only their jobs and an interviewer sees only their interviews.
- Resume files are accessed through short-lived presigned URLs, never public buckets.

### Fairness and privacy

- `matching-service` never receives name, email, phone, photo, date of birth, gender, address or nationality. The Elasticsearch profile contains only skills, experience, education level and resume text with contact details stripped.
- Every match score stores its inputs, weights and `algorithm_version`, so any decision can be audited later.
- An admin can erase a candidate, or create a link with which the candidate, who has no account, sees and erases their own data (valid 7 days, only a hash is stored).
- Candidate deletion propagates through a `CandidateDeleted` event; each service removes its copy. `resume-service` deletes the rows at once and the files from a retried job, so an object store outage delays the erasure but cannot lose it. Events already in Kafka remain until the topic's retention (7 days) expires.
- Anonymization is rule-based. It removes the header block, personal, education and reference sections, the candidate's name, contact lines, links and years, but unusual layouts can still let a detail through.
- A retention job removes candidate data after a configurable period (`CANDIDATE_RETENTION`, default 24 months after the last activity). Uploads, applications, stage changes, notes, interviews and feedback all count as activity.

### Errors

All services return [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details via Spring's `ProblemDetail`. See [API design](04-api-design.md#error-format).

### Gateway

- Limits requests per user, or per address without a login: 20 per second after a burst of 100 (`429` with `Retry-After`). Counted in memory, so each gateway instance counts alone. Behind another proxy, all callers without a login would share one address; configure trusted forwarded headers first.
- Answers `503` when a service is down and `504` when it takes over 30 seconds, in the usual error format.
- `GET /applications/{id}/decision-view` combines the application, its match score and the interview summary. If matching or evaluation does not answer within 3 seconds, its part is missing and named.
- Browsers may call the API only from the origins in `CORS_ALLOWED_ORIGINS` (none by default).

### Observability

- `/actuator/health` on every service, used by the Compose health checks; `/actuator/prometheus` with a token
- `talentlens.outbox.oldest.unsent` (age of the oldest unsent event) and `talentlens.events.dead.lettered` are the metrics to alert on
- One trace ID per request, in logs, error bodies and events. It is passed on in HTTP headers and Kafka messages, and stored with queued resumes and scores, so background work continues it. Spans are not exported
- Logs are JSON (Elastic Common Schema) in Compose and plain text otherwise

## Key decisions

| Decision | Choice | Alternatives considered | Reasoning |
|----------|--------|------------------------|-----------|
| Service style | 4 microservices + gateway | Modular monolith | Shows event-driven design and service boundaries, which is the learning goal. The shared `common` module and phase-by-phase build keep the overhead manageable. A modular monolith is the safer choice if speed matters more than demonstrating distributed patterns. |
| Database layout | One Postgres instance, a database per service | Shared schema | Services stay decoupled without running four Postgres containers |
| Auth | Keycloak | Self-built JWT issuer, Spring Authorization Server | Realistic OIDC setup with far less custom security code |
| Ranking | Transparent weighted formula + Elasticsearch relevance | Embeddings, ML model | Explainable, deterministic and testable. Embeddings (pgvector) can be added later as one more scored component. |
| Resume parsing | Local Tika + rules | Third-party parsing API, LLM | No cost, no data leaving the system, reproducible tests |
| Event publishing | Transactional outbox | Direct `KafkaTemplate.send` | Avoids dual-write inconsistency |
| Synchronous calls between services | Avoided; read models built from events | REST calls between services | No cascading failures; each service can answer from its own data |
