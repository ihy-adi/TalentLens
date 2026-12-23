package com.talentlens.matching.domain;

import java.math.BigDecimal;
import java.util.UUID;

import com.talentlens.common.events.DomainEvent;
import com.talentlens.common.events.Topics;

/** Published when an application gets its first score or its score changes. */
public record MatchScoreComputed(UUID applicationId, UUID jobId, BigDecimal totalScore, String algorithmVersion)
        implements DomainEvent {

    @Override
    public String topic() {
        return Topics.MATCHING_SCORE;
    }

    @Override
    public UUID aggregateId() {
        return applicationId;
    }
}
