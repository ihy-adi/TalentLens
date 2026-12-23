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
| `S_text` | 0.15 | Share of the job description's key terms that the resume text covers |

### Components

**Skill coverage** (same formula for required and preferred):

```text
S_skills = Σ importance(matched skills) / Σ importance(all skills in the list)
```

A component the job says nothing about (no required skills, no preferred skills, or a description without key terms) has no score, and its weight is redistributed proportionally to the others. If all the weight was on such components, experience gets it.

**Experience fit:**

```text
if requiredYears == 0:            S_experience = 1.0
elif candidateYears >= required:  S_experience = 1.0
else:                             S_experience = candidateYears / requiredYears
```

No bonus for exceeding the minimum. More years is not automatically better, and over-rewarding it disadvantages early-career candidates. When the resume contains no dated work experience the explanation says so, because the parser may have missed it.

**Text relevance:**

```text
S_text = min(1, matchedTerms / (0.5 × totalTerms))
```

1. Elasticsearch splits the job description into distinct key terms with the same English analyzer as the index: stemmed ("deploying" becomes "deploy"), without stop words, filler such as "we" and "you", and plain numbers; at most 300.
2. A query in which every term scores exactly 1 counts how many of them the anonymized resume contains.
3. Covering half of the terms earns full marks, because no resume repeats a whole job description.

The first design normalized BM25 scores with min-max across the job's applicants. It was dropped because the worst applicant always got 0 however good the fit, every score changed when somebody else applied, and BM25 also depends on all other documents in the index. That contradicts fairness rule 6 (scores are reproducible from their stored inputs).

### Knockout flag (not a filter)

If a candidate is missing **more than half** of the required skills, the ranking response sets `"belowThreshold": true`. The candidate still appears; recruiters decide.

### Explanation

Every score stores human-readable reasons generated from the components, for example:

- "Matches 4 of 5 required skills (missing: kubernetes)."
- "Has 3 years of experience; the role asks for 5."
- "Resume text is a moderate fit for the job description (6 of 20 key terms)."

Reasons are ordered by weight; the ranking shows the first two.

Text relevance bands: `≥ 0.7` strong, `0.4–0.7` moderate, `< 0.4` weak.

### When scores are computed

| Trigger | Action |
|---------|--------|
| `ApplicationSubmitted` | Compute (or mark `PENDING_RESUME` if no parsed resume yet) |
| `ResumeParsed` | Compute for all of that candidate's active applications, using the candidate's newest readable resume |
| `ResumeParsingFailed` | Mark `FAILED` when the candidate has no readable resume, so a person looks at it |
| `JobUpdated` (skills, years, description) | Mark that job's scores `STALE`, recompute in batches |
| `PUT` or `DELETE /jobs/{id}/scoring-weights` | Recompute for that job |
| `PUT /scoring-weights/default` | Recompute all jobs without weights of their own |
| `POST /jobs/{id}/rankings/recompute` | Manual recompute |

Applications in `REJECTED`, `WITHDRAWN` or `HIRED` are not recomputed. Events may arrive in any order. Requests wait in a Postgres queue, so nothing is lost while Elasticsearch is down; existing rankings stay readable meanwhile.

### Versioning

`algorithm_version` (for example `v1.0`) is stored with every score. Changing the formula bumps the version; old scores stay readable and can be recomputed.

## Fairness rules

These are hard rules enforced in code and covered by tests:

1. `matching-service` events and the Elasticsearch index never contain name, email, phone, address, photo, date of birth, gender, nationality or marital status.
2. `resume-service` strips the candidate's name, contact details (emails, phone numbers, URLs, the header block), the education and references sections, and years to produce `anonymized_text` before publishing `ResumeParsed`.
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

Calculated from the submitted scorecards when it is read. `EvaluationSummaryUpdated` is published after each submission:

- `weighted_average` = mean of `scorecard_score` across submitted scorecards
- `competency_averages` = mean rating per competency
- `recommendation_counts` = count of each `STRONG_NO / NO / YES / STRONG_YES`
- `high_disagreement` = `true` when the population standard deviation of `scorecard_score` is ≥ 1.0, **or** the submitted scorecards include both a `STRONG_NO` and a `STRONG_YES`

`high_disagreement` tells the hiring manager to hold a debrief instead of relying on the average.

### Blind feedback rule

An interviewer cannot read other interviewers' scorecards for an application until they have submitted their own; with two interviews for the application, both. Recruiters, hiring managers and admins can always read submitted scorecards. This reduces anchoring bias.

## Combined candidate view

`GET /applications/{id}/decision-view` at the gateway level (or a small aggregation endpoint in `ats-service` later) combines:

- Pipeline stage and history (ATS)
- Match score and explanation (matching)
- Evaluation summary (evaluation)

v1 keeps these as three separate calls; the combined view is a phase 5 nice-to-have.
