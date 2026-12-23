package com.talentlens.evaluation.domain;

import java.math.BigDecimal;
import java.util.UUID;

import com.talentlens.common.events.DomainEvent;
import com.talentlens.common.events.Topics;

/** Events published by this service. Ratings, evidence and comments stay here. */
public final class EvaluationEvents {

    private EvaluationEvents() {
    }

    private interface InterviewEvent extends DomainEvent {

        UUID interviewId();

        @Override
        default String topic() {
            return Topics.EVALUATION_INTERVIEW;
        }

        @Override
        default UUID aggregateId() {
            return interviewId();
        }
    }

    /** Lets resume-service show the resume to the interviewer. */
    public record InterviewScheduled(UUID interviewId, UUID applicationId, UUID candidateId, UUID interviewerId)
            implements InterviewEvent {
    }

    public record InterviewCancelled(UUID interviewId, UUID applicationId, UUID candidateId, UUID interviewerId)
            implements InterviewEvent {
    }

    private interface ScorecardEvent extends DomainEvent {

        UUID applicationId();

        @Override
        default String topic() {
            return Topics.EVALUATION_SCORECARD;
        }

        @Override
        default UUID aggregateId() {
            return applicationId();
        }
    }

    public record ScorecardSubmitted(UUID scorecardId, UUID applicationId, UUID interviewerId,
                                     Recommendation recommendation) implements ScorecardEvent {
    }

    public record EvaluationSummaryUpdated(UUID applicationId, BigDecimal weightedAverage, boolean highDisagreement)
            implements ScorecardEvent {
    }
}
