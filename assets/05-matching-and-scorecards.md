# Matching and scorecards

This document defines the two "decision support" algorithms. Both are deliberately simple, deterministic and explainable.

## Match score

### Inputs

- **Job profile**: required skills (with importance 1–5), preferred skills (with importance), minimum years of experience, description text
- **Candidate profile** (anonymized): skills, total years of experience, anonymized resume text

### Formula

```text
total = 100 × ( w_req  × S_required
              + w_pref × S_preferred
              + w_exp  × S_experience
              + w_text × S_text )
```

Default weights (configurable globally and per job, must sum to 1.0):

| Component | Weight | Meaning |
|-----------|--------|---------|
| `S_required` | 0.50 | How many required skills the candidate has, weighted by importance |
| `S_preferred` | 0.15 | Same, for preferred skills |
| `S_experience` | 0.20 | How the candidate's years compare to the minimum |
| `S_text` | 0.15 | Elasticsearch relevance of resume text to the job description |

### Components

**Skill coverage** (same formula for required and preferred):

```text
S_skills = Σ importance(matched skills) / Σ importance(all skills in the list)
```

If the job lists no preferred skills, `S_preferred = 1.0` and its weight is redistributed proportionally to the other components.

**Experience fit:**

```text
if requiredYears == 0:            S_experience = 1.0
elif candidateYears >= required:  S_experience = 1.0
else:                             S_experience = candidateYears / requiredYears
```

No bonus for exceeding the minimum. More years is not automatically better, and over-rewarding it disadvantages early-career candidates.

**Text relevance:**

1. Run an Elasticsearch `more_like_this` / `match` query of the job description against `anonymizedText`, filtered to candidates who applied to this job.
2. Normalize BM25 scores to 0–1 using min-max across that job's applicant pool.
3. With fewer than 3 applicants, use a fixed normalization constant so a single applicant does not automatically get 1.0.

### Knockout flag (not a filter)

If a candidate is missing **more than half** of the required skills, the ranking response sets `"belowThreshold": true`. The candidate still appears; recruiters decide.

### Explanation

Every score stores human-readable reasons generated from the components, for example:

- "Matches 4 of 5 required skills (missing: Kubernetes)."
- "Has 3 years of experience; the role asks for 5."
- "Resume text is a moderate fit for the job description."

Text relevance bands: `≥ 0.7` strong, `0.4–0.7` moderate, `< 0.4` weak.

### When scores are computed

| Trigger | Action |
|---------|--------|
| `ApplicationSubmitted` | Compute (or mark `PENDING_RESUME` if no parsed resume yet) |
| `ResumeParsed` | Compute for all of that candidate's active applications |
| `JobUpdated` (skills, years, description) | Mark that job's scores `STALE`, recompute in batches |
| `PUT /jobs/{id}/scoring-weights` | Recompute for that job |
| `POST /jobs/{id}/rankings/recompute` | Manual recompute |

Applications in `REJECTED`, `WITHDRAWN` or `HIRED` are not recomputed.

### Versioning

`algorithm_version` (for example `v1.0`) is stored with every score. Changing the formula bumps the version; old scores stay readable and can be recomputed.

## Fairness rules

These are hard rules enforced in code and covered by tests:

1. `matching-service` events and the Elasticsearch index never contain name, email, phone, address, photo, date of birth, gender, nationality or marital status.
2. `resume-service` strips contact details (emails, phone numbers, URLs, the header block) to produce `anonymized_text` before publishing `ResumeParsed`.
3. Education institution names are not used in scoring (they act as a proxy for socioeconomic background). Only `highestEducationLevel` is indexed, and v1 does not score it.
4. Graduation years and employment dates are not scored directly, only total years of experience (dates are an age proxy).
5. Rankings never auto-reject. The lowest action the system takes is a `belowThreshold` flag.
6. Every score is reproducible from its stored inputs, weights and algorithm version.

A test fixture of "twin" resumes (identical skills and experience, different names, schools and contact details) must produce identical scores.

## Scorecard aggregation

### Ratings scale

| Rating | Label | Guidance |
|--------|-------|----------|
| 1 | Strong no | Clear evidence the candidate does not meet the bar |
| 2 | No | Some gaps; would not hire on this competency |
| 3 | Yes | Meets the bar with evidence |
| 4 | Strong yes | Exceeds the bar with strong evidence |

A 4-point scale with no midpoint forces a decision. Each rating requires a written `evidence` field.

### Per-scorecard score

```text
scorecard_score = Σ (competency.weight × rating)     -- range 1.0 to 4.0
```

### Per-application summary

Recomputed whenever a scorecard is submitted:

- `weighted_average` = mean of `scorecard_score` across submitted scorecards
- `competency_averages` = mean rating per competency
- `recommendation_counts` = count of each `STRONG_NO / NO / YES / STRONG_YES`
- `high_disagreement` = `true` when the standard deviation of `scorecard_score` is ≥ 1.0, **or** the submitted scorecards include both a `STRONG_NO` and a `STRONG_YES`

`high_disagreement` tells the hiring manager to hold a debrief instead of relying on the average.

### Blind feedback rule

An interviewer cannot read other interviewers' scorecards for an application until they have submitted their own. Recruiters, hiring managers and admins can always read submitted scorecards. This reduces anchoring bias.

## Combined candidate view

`GET /applications/{id}/decision-view` at the gateway level (or a small aggregation endpoint in `ats-service` later) combines:

- Pipeline stage and history (ATS)
- Match score and explanation (matching)
- Evaluation summary (evaluation)

v1 keeps these as three separate calls; the combined view is a phase 5 nice-to-have.
