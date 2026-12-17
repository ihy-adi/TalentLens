# TalentLens planning docs

TalentLens is a Java backend that helps recruiters choose candidates. It combines four capabilities:

1. **Applicant tracking (ATS)**: jobs, candidates, applications and a hiring pipeline
2. **Resume parsing**: turn uploaded PDF/DOCX resumes into structured profiles
3. **Matching and ranking**: score candidates against a job, with an explanation for every score
4. **Structured scorecards**: rubric-based interview feedback, aggregated into a hiring signal

> "TalentLens" is a working name. Rename it whenever you like.

## Documents

| # | Document | What it covers |
|---|----------|----------------|
| 1 | [Project plan](01-project-plan.md) | Goals, scope, phases, milestones, definition of done |
| 2 | [Architecture](02-architecture.md) | Services, tech stack, event flows, security, key decisions |
| 3 | [Data model](03-data-model.md) | Tables per service, ER diagrams, Elasticsearch index |
| 4 | [API design](04-api-design.md) | REST endpoints, Kafka events, error format |
| 5 | [Matching and scorecards](05-matching-and-scorecards.md) | Scoring formula, explanations, fairness rules, scorecard aggregation |

## Local environment (checked 2026-12-17)

- Java: OpenJDK 21
- Build: Maven (Gradle not installed)
- Containers: Docker
