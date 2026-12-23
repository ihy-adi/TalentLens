# TalentLens

TalentLens is a Java backend that helps recruiters choose candidates. It combines four capabilities:

1. **Applicant tracking (ATS)**: jobs, candidates, applications and a hiring pipeline
2. **Resume parsing**: turn uploaded PDF/DOCX resumes into structured profiles
3. **Matching and ranking**: score candidates against a job, with an explanation for every score
4. **Structured scorecards**: rubric-based interview feedback, aggregated into a hiring signal

> "TalentLens" is a working name. Rename it whenever you like.

## Run it

You need only [Docker](https://docs.docker.com/get-docker/), with about 4 GB of memory for it.

```bash
./start.sh
```

The first run creates a `.env` file with random passwords and builds everything, which takes several minutes. Then walk through the whole app, from job posting to hire:

```bash
docker compose run --rm demo
```

The demo posts a job, uploads ten invented resumes, shows the ranking with its reasons, runs three interviews and hires someone. Every step is checked, so it is also the end-to-end test.

To try things yourself, open the [API documentation](http://localhost:8081/swagger-ui.html) (ports 8082, 8083 and 8084 for the other services) and log in with a token:

```bash
set -a; . ./.env; set +a
curl -s http://localhost:8180/realms/talentlens/protocol/openid-connect/token \
  -d grant_type=password -d client_id=talentlens-api \
  -d username=recruiter --data-urlencode "password=$TALENTLENS_DEMO_PASSWORD"
```

| User | Role |
|------|------|
| `admin` | `ADMIN` |
| `recruiter` | `RECRUITER` |
| `hiring.manager` | `HIRING_MANAGER` |
| `interviewer1`, `interviewer2`, `interviewer3` | `INTERVIEWER` |

`docker compose --profile apps stop` stops everything and keeps the data. This setup is for one computer: Keycloak runs in development mode, and Elasticsearch and Kafka have no passwords.

## How it works

```mermaid
flowchart LR
    client[Client] -->|log in| kc[Keycloak]
    client -->|request + token| gw[API gateway :8080]
    gw --> ats[ats-service<br/>jobs, applications]
    gw --> res[resume-service<br/>files, parsing]
    gw --> mat[matching-service<br/>scores, rankings]
    gw --> eva[evaluation-service<br/>interviews, scorecards]
    ats & res & mat & eva <-->|events| kafka[(Kafka)]
    ats & res & mat & eva --> pg[(PostgreSQL<br/>one database each)]
    res --> minio[(MinIO)]
    mat --> es[(Elasticsearch)]
```

Services never call each other. Each one keeps its own data and tells the others about changes through events, so one being down does not stop the rest.

- **The system recommends, people decide.** Nobody is rejected automatically, and every score comes with its reasons.
- **Matching never receives names, contact details or schools.** They are removed by rules, so an unusual resume can still let a detail through.
- **Interviewers write independently.** They see other scorecards only after submitting their own.
- **Candidates can be erased everywhere**, on request or after 24 months without activity (`CANDIDATE_RETENTION`).

## Develop

Java 21 and Docker. `./mvnw test` runs the unit tests; `./mvnw verify` also runs the integration tests against real databases in containers. Every push is tested on GitHub, including the demo.

Optional settings go into `.env`: `CANDIDATE_RETENTION`, `RATE_LIMIT_PER_SECOND` and `RATE_LIMIT_BURST` (per user, 20 and 100 by default) and `CORS_ALLOWED_ORIGINS` (web pages that may call the API). Restart with `./start.sh`.

When a message cannot be handled, it moves to a dead-letter topic and the service logs an error. After fixing the cause, put such messages back:

```bash
docker compose exec kafka bash /scripts/replay-dead-letters.sh ats.application
```

Worth alerting on, from `/actuator/prometheus`: `talentlens_outbox_oldest_unsent_seconds` (events are not getting out) and `talentlens_events_dead_lettered_total`.

## Documents

| # | Document | What it covers |
|---|----------|----------------|
| 1 | [Project plan](assets/01-project-plan.md) | Goals, scope, phases, milestones, definition of done |
| 2 | [Architecture](assets/02-architecture.md) | Services, tech stack, event flows, security, key decisions |
| 3 | [Data model](assets/03-data-model.md) | Tables per service, ER diagrams, Elasticsearch index |
| 4 | [API design](assets/04-api-design.md) | REST endpoints, Kafka events, error format |
| 5 | [Matching and scorecards](assets/05-matching-and-scorecards.md) | Scoring formula, explanations, fairness rules, scorecard aggregation |
