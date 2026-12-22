package com.talentlens.ats.domain;

import java.util.Set;

/** Pipeline stages and the moves allowed between them. */
public enum ApplicationStage {
    APPLIED, SCREENING, INTERVIEW, OFFER, HIRED, REJECTED, WITHDRAWN;

    /** Stages this one can move to; empty for terminal stages. */
    public Set<ApplicationStage> next() {
        return switch (this) {
            case APPLIED -> Set.of(SCREENING, REJECTED, WITHDRAWN);
            case SCREENING -> Set.of(INTERVIEW, REJECTED, WITHDRAWN);
            case INTERVIEW -> Set.of(OFFER, REJECTED, WITHDRAWN);
            case OFFER -> Set.of(HIRED, REJECTED, WITHDRAWN);
            case HIRED, REJECTED, WITHDRAWN -> Set.of();
        };
    }

    public boolean canMoveTo(ApplicationStage target) {
        return next().contains(target);
    }

    /** Hiring decisions, reserved for the job's hiring manager and admins. */
    public boolean isHiringDecision() {
        return this == OFFER || this == HIRED;
    }
}
