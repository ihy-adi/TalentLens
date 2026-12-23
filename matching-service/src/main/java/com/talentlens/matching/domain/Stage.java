package com.talentlens.matching.domain;

import java.util.Arrays;
import java.util.List;

/** Pipeline stages of ats-service. */
public enum Stage {
    APPLIED, SCREENING, INTERVIEW, OFFER, HIRED, REJECTED, WITHDRAWN;

    /** Applications in these stages are no longer rescored. */
    public boolean isFinal() {
        return this == HIRED || this == REJECTED || this == WITHDRAWN;
    }

    /** What a ranking shows unless the caller asks for a stage. */
    public static List<Stage> ranked() {
        return Arrays.stream(values()).filter(stage -> stage != REJECTED && stage != WITHDRAWN).toList();
    }
}
