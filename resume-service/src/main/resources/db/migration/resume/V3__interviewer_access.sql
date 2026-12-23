-- Who interviews whom, from evaluation-service events. Interviewers may read these candidates' resumes.
CREATE TABLE interview_ref (
    interview_id   UUID PRIMARY KEY,
    candidate_id   UUID NOT NULL,
    interviewer_id UUID NOT NULL
);

CREATE INDEX idx_interview_ref_candidate ON interview_ref (candidate_id, interviewer_id);
