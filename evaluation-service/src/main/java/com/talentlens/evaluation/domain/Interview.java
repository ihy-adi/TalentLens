package com.talentlens.evaluation.domain;

import java.time.Instant;
import java.util.UUID;

import com.talentlens.common.error.ApiException;

/** @param resumeId the resume the candidate applied with; {@code null} when there was none */
public record Interview(UUID id, UUID applicationId, UUID jobId, UUID candidateId, UUID resumeId, UUID interviewerId,
                        InterviewType type, Instant scheduledAt, InterviewStatus status) {

    /** Only an interview without feedback can still be moved or cancelled. */
    public void requireScheduled() {
        if (status != InterviewStatus.SCHEDULED) {
            throw ApiException.businessRule("interview-not-scheduled", "Interview is not scheduled",
                    "The interview is " + status + " and can no longer be changed.");
        }
    }
}
