# API design

All endpoints sit behind the gateway at `/api/v1/...`. The gateway routes by path prefix:

| Prefix | Service |
|--------|---------|
| `/api/v1/jobs`, `/api/v1/candidates`, `/api/v1/applications`, `/api/v1/privacy` | `ats-service` |
| `/api/v1/resumes` | `resume-service` |
| `/api/v1/matching/...` | `matching-service` |
| `/api/v1/evaluation/...` | `evaluation-service` |

Every request needs `Authorization: Bearer <JWT>`.

## Conventions

- JSON, `camelCase` fields, ISO 8601 timestamps in UTC
- Pagination: `?page=0&size=20&sort=appliedAt,desc` returning `{ "content": [...], "page": { "number", "size", "totalElements", "totalPages" } }`
- `POST` returns `201 Created` with a `Location` header
- Optimistic locking: responses include `ETag`; updates may send `If-Match` and get `412` on conflict (jobs and applications; candidate edits are last-write-wins per field)
- Idempotent creates accept an optional `Idempotency-Key` header (not implemented yet)
- `sort` accepts only the documented columns of each list; anything else is a `400`

## ats-service

### Jobs

| Method | Path | Roles | Description |
|--------|------|-------|-------------|
| `POST` | `/jobs` | RECRUITER, ADMIN | Create a draft job |
| `GET` | `/jobs` | all | List jobs; filters `status`, `department`, `hiringManagerId`, `q` |
| `GET` | `/jobs/{jobId}` | all | Job details with skills |
| `PUT` | `/jobs/{jobId}` | RECRUITER, ADMIN | Update job (title, description, skills, years) |
| `POST` | `/jobs/{jobId}/publish` | RECRUITER, ADMIN | `DRAFT → OPEN` |
| `POST` | `/jobs/{jobId}/close` | RECRUITER, HIRING_MANAGER, ADMIN | `OPEN → CLOSED` |
| `GET` | `/jobs/{jobId}/pipeline` | RECRUITER, HIRING_MANAGER, ADMIN | Count of applications per stage |

Create job request:

```json
{
  "title": "Senior Backend Engineer",
  "department": "Platform",
  "location": "Bengaluru (hybrid)",
  "employmentType": "FULL_TIME",
  "description": "We build event-driven services in Java...",
  "minYearsExperience": 5,
  "hiringManagerId": "0b9e...",
  "skills": [
    { "name": "Java",        "requirement": "REQUIRED",  "importance": 5 },
    { "name": "Spring Boot", "requirement": "REQUIRED",  "importance": 5 },
    { "name": "Kafka",       "requirement": "REQUIRED",  "importance": 3 },
    { "name": "AWS",         "requirement": "PREFERRED", "importance": 2 }
  ]
}
```

### Candidates

| Method | Path | Roles | Description |
|--------|------|-------|-------------|
| `POST` | `/candidates` | RECRUITER, ADMIN | Create candidate; `409` if email exists (response links the existing one) |
| `GET` | `/candidates` | RECRUITER, ADMIN | Search by `q` (name/email), `source` |
| `GET` | `/candidates/{candidateId}` | RECRUITER, HIRING_MANAGER, ADMIN | Profile with applications and resume status |
| `PATCH` | `/candidates/{candidateId}` | RECRUITER, ADMIN | Update contact fields |
| `DELETE` | `/candidates/{candidateId}` | ADMIN | Erase candidate data everywhere (emits `CandidateDeleted`) |
| `POST` | `/candidates/{candidateId}/privacy-link` | ADMIN | Create a token for the candidate, shown once and valid 7 days; replaces the previous one |
| `POST` | `/privacy/data` | no login | `{ token }`; shows the candidate what is stored about them |
| `POST` | `/privacy/erase` | no login | `{ token }`; erases the candidate everywhere |

### Applications

| Method | Path | Roles | Description |
|--------|------|-------|-------------|
| `POST` | `/applications` | RECRUITER, ADMIN | `{ jobId, candidateId, resumeId }`; job must be `OPEN` |
| `GET` | `/applications` | RECRUITER, HIRING_MANAGER, ADMIN | Filters `jobId`, `stage`, `candidateId` |
| `GET` | `/applications/{applicationId}` | RECRUITER, HIRING_MANAGER, ADMIN | Details with current stage |
| `GET` | `/applications/{applicationId}/decision-view` | RECRUITER, HIRING_MANAGER, ADMIN | Combined by the gateway: `application`, `history`, `matchScore`, `evaluation`; `unavailable` names services that did not answer |
| `POST` | `/applications/{applicationId}/stage` | RECRUITER, HIRING_MANAGER, ADMIN | `{ toStage, reason }`; validated against the state machine |
| `GET` | `/applications/{applicationId}/history` | RECRUITER, HIRING_MANAGER, ADMIN | Stage history |
| `POST` | `/applications/{applicationId}/notes` | RECRUITER, HIRING_MANAGER, ADMIN | Add a note |
| `GET` | `/applications/{applicationId}/notes` | RECRUITER, HIRING_MANAGER, ADMIN | List notes |

Hiring managers reach only the jobs assigned to them, and the applications and candidates on those jobs; anything else answers `404`.

## resume-service

| Method | Path | Roles | Description |
|--------|------|-------|-------------|
| `POST` | `/resumes` | RECRUITER, ADMIN | `multipart/form-data`: `file`, `candidateId`. Returns `202 Accepted` with `status: UPLOADED`, or `200` with the existing resume when the candidate already has this file. `413` over 5 MB, `415` for other file types |
| `GET` | `/resumes/{resumeId}` | RECRUITER, HIRING_MANAGER*, INTERVIEWER**, ADMIN | Metadata and status |
| `GET` | `/resumes/{resumeId}/parsed` | RECRUITER, HIRING_MANAGER*, INTERVIEWER**, ADMIN | Structured profile (skills, experience, education); `409` until parsed |
| `GET` | `/resumes/{resumeId}/download` | RECRUITER, HIRING_MANAGER*, ADMIN, INTERVIEWER** | Returns a presigned URL valid for 5 minutes |
| `POST` | `/resumes/{resumeId}/reparse` | ADMIN | Re-run parsing (for example after a parser upgrade). `202`, or `409` when it is already waiting |
| `GET` | `/candidates/{candidateId}/resumes` | RECRUITER, ADMIN | All resumes for a candidate |

\* Hiring managers only for candidates who applied to their jobs; other resumes answer `404`.

\*\* Interviewers only for candidates they are assigned to interview, until the interview is cancelled. The interview shows the `resumeId`.

Parsed resume response:

```json
{
  "resumeId": "c71d...",
  "status": "PARSED",
  "parserVersion": "1.0.0",
  "totalYearsExperience": 6.5,
  "highestEducationLevel": "BACHELORS",
  "skills": [
    { "name": "java", "confidence": 0.98, "mentionCount": 7 },
    { "name": "spring boot", "confidence": 0.95, "mentionCount": 4 }
  ],
  "experience": [
    { "company": "Acme Corp", "title": "Backend Engineer", "startDate": "2021-03-01", "endDate": null }
  ],
  "education": [
    { "institution": "State University", "degree": "B.Tech", "level": "BACHELORS", "fieldOfStudy": "Computer Science", "graduationYear": 2019 }
  ]
}
```

## matching-service

| Method | Path | Roles | Description |
|--------|------|-------|-------------|
| `GET` | `/matching/jobs/{jobId}/rankings` | RECRUITER, HIRING_MANAGER*, ADMIN | Ranked applications; filters `minScore`, `stage`, `includeBelowThreshold` (default `true`), with `page` and `size` (up to 100) |
| `GET` | `/matching/applications/{applicationId}/score` | RECRUITER, HIRING_MANAGER*, ADMIN | Full breakdown and explanation |
| `POST` | `/matching/jobs/{jobId}/rankings/recompute` | RECRUITER, ADMIN | Recompute all scores for the job (`202 Accepted`) |
| `GET` | `/matching/jobs/{jobId}/scoring-weights` | RECRUITER, HIRING_MANAGER*, ADMIN | Effective weights (job override or global default) |
| `PUT` | `/matching/jobs/{jobId}/scoring-weights` | HIRING_MANAGER*, ADMIN | Set per-job weights; `422` unless they add up to 1 |
| `DELETE` | `/matching/jobs/{jobId}/scoring-weights` | HIRING_MANAGER*, ADMIN | Return the job to the default weights |
| `PUT` | `/matching/scoring-weights/default` | ADMIN | Set global default weights |

\* Hiring managers only for their own jobs; others answer `404`.

Rejected and withdrawn applications appear only when requested with `stage`, without a rank. Equal scores share a rank, filters do not change ranks, and applications without a score come last with `rank: null`.

Rankings response:

```json
{
  "jobId": "5a2f...",
  "algorithmVersion": "v1.0",
  "weights": { "requiredSkills": 0.5, "preferredSkills": 0.15, "experience": 0.2, "textRelevance": 0.15 },
  "content": [
    {
      "rank": 1,
      "applicationId": "a3e9...",
      "candidateId": "9d41...",
      "stage": "SCREENING",
      "totalScore": 84.3,
      "status": "COMPUTED",
      "belowThreshold": false,
      "topReasons": [
        "Matches 4 of 5 required skills (missing: kubernetes).",
        "Has 6.5 years of experience; the role asks for 5."
      ]
    }
  ],
  "page": { "number": 0, "size": 20, "totalElements": 37, "totalPages": 2 }
}
```

Rankings return IDs only. The client fetches names from `ats-service`, which keeps personal data out of the matching service.

## evaluation-service

| Method | Path | Roles | Description |
|--------|------|-------|-------------|
| `POST` | `/evaluation/jobs/{jobId}/scorecard-template` | HIRING_MANAGER*, RECRUITER, ADMIN | Create or replace template with 1 to 10 competencies and weights; existing interviews keep their version |
| `GET` | `/evaluation/jobs/{jobId}/scorecard-template` | all* | Get the current template |
| `POST` | `/evaluation/interviews` | RECRUITER, HIRING_MANAGER*, ADMIN | `{ applicationId, interviewerId, interviewType, scheduledAt }`; creates an empty draft scorecard. `422` without a template or when the application is closed |
| `GET` | `/evaluation/interviews` | all* | Interviewers get their own, hiring managers those on their jobs; filters `applicationId`, `mine`, with `page` and `size` |
| `GET` | `/evaluation/interviews/{interviewId}` | interviewer, RECRUITER, HIRING_MANAGER*, ADMIN | One interview with its scorecard's ID and status |
| `PATCH` | `/evaluation/interviews/{interviewId}` | RECRUITER, HIRING_MANAGER*, ADMIN | `{ scheduledAt, status: "CANCELLED" }`, both optional; `422` once feedback is submitted |
| `GET` | `/evaluation/scorecards/{scorecardId}` | owner; others once submitted** | Get scorecard; a draft is visible only to its owner |
| `PUT` | `/evaluation/scorecards/{scorecardId}` | owner | Save draft ratings, evidence, recommendation; accepts `If-Match` |
| `POST` | `/evaluation/scorecards/{scorecardId}/submit` | owner | Validate all competencies rated with evidence, then lock |
| `GET` | `/evaluation/applications/{applicationId}/scorecards` | RECRUITER, HIRING_MANAGER*, ADMIN, INTERVIEWER** | Submitted scorecards |
| `GET` | `/evaluation/applications/{applicationId}/summary` | RECRUITER, HIRING_MANAGER*, ADMIN | Aggregated summary |

\* Hiring managers only for their own jobs; others answer `404`. A manager who interviews for somebody else's job counts as an interviewer there.

\*\* Blind rule: an interviewer gets `403` until all of their own scorecards for that application are submitted (cancelled interviews do not count), and `404` for applications they do not interview for.

Submit scorecard request (`PUT` body before submit):

```json
{
  "ratings": [
    { "competencyId": "c1...", "rating": 3, "evidence": "Designed an idempotent consumer and explained the trade-offs clearly." },
    { "competencyId": "c2...", "rating": 4, "evidence": "Wrote clean, tested code; refactored without prompting." }
  ],
  "recommendation": "YES",
  "summary": "Strong fundamentals; a little light on Kubernetes."
}
```

Summary response:

```json
{
  "applicationId": "a3e9...",
  "submittedCount": 3,
  "pendingCount": 1,
  "weightedAverage": 3.2,
  "competencyAverages": { "Problem solving": 3.3, "Code quality": 3.7, "System design": 2.7, "Communication": 3.0 },
  "recommendationCounts": { "STRONG_NO": 0, "NO": 1, "YES": 1, "STRONG_YES": 1 },
  "highDisagreement": false
}
```

## Kafka events

| Topic | Event | Key | Payload (main fields) |
|-------|-------|-----|------------------------|
| `ats.job` | `JobPublished`, `JobUpdated`, `JobClosed` | `jobId` | `jobId, title, description, minYearsExperience, requiredSkills[], preferredSkills[], status, hiringManagerId, version` |
| `ats.candidate` | `CandidateCreated`, `CandidateDeleted` | `candidateId` | `candidateId` only (no personal data on the bus) |
| `ats.application` | `ApplicationSubmitted` | `applicationId` | `applicationId, jobId, candidateId, resumeId, appliedAt, version` |
| `ats.application` | `ApplicationStageChanged` | `applicationId` | `applicationId, jobId, fromStage, toStage, changedAt, version` |
| `resume.resume` | `ResumeUploaded` | `resumeId` | `resumeId, candidateId` |
| `resume.resume` | `ResumeParsed` | `resumeId` | `resumeId, candidateId, skills[], totalYearsExperience, highestEducationLevel, jobTitles[], anonymizedText, parserVersion` |
| `resume.resume` | `ResumeParsingFailed` | `resumeId` | `resumeId, candidateId, reason` |
| `matching.score` | `MatchScoreComputed` | `applicationId` | `applicationId, jobId, totalScore, algorithmVersion` |
| `evaluation.interview` | `InterviewScheduled`, `InterviewCancelled` | `interviewId` | `interviewId, applicationId, candidateId, interviewerId` |
| `evaluation.scorecard` | `ScorecardSubmitted` | `applicationId` | `scorecardId, applicationId, interviewerId, recommendation` |
| `evaluation.scorecard` | `EvaluationSummaryUpdated` | `applicationId` | `applicationId, weightedAverage, highDisagreement` |

Failed consumer messages retry three times with backoff, then go to a `<topic>.DLT` dead-letter topic. While the database is unreachable the consumer waits and retries instead, so an outage does not dead-letter good messages.

## Error format

RFC 9457 problem details:

```json
{
  "type": "https://talentlens.dev/problems/invalid-stage-transition",
  "title": "Invalid stage transition",
  "status": 422,
  "detail": "Cannot move application from APPLIED to OFFER.",
  "instance": "/api/v1/applications/a3e9.../stage",
  "traceId": "4bf92f3577b34da6",
  "errors": []
}
```

| Status | When |
|--------|------|
| `400` | Malformed JSON or validation failure (`errors[]` lists field messages) |
| `401` | Missing or invalid token |
| `403` | Authenticated but not allowed (role or data-level rule) |
| `404` | Resource not found or not visible to the caller |
| `409` | Duplicate (candidate email, application for same job) |
| `412` | `If-Match` version conflict |
| `413` | Resume file too large |
| `415` | Unsupported resume file type |
| `422` | Business rule violation (stage transition, weights not summing to 1.0, submitting incomplete scorecard) |
| `429` | Too many requests; wait as long as `Retry-After` says |
| `503`, `504` | A service is down or too slow |
