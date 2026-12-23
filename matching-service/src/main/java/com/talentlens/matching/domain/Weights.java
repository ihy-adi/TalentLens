package com.talentlens.matching.domain;

import java.math.BigDecimal;

/** How much each component counts. The four weights add up to 1. */
public record Weights(BigDecimal requiredSkills, BigDecimal preferredSkills, BigDecimal experience,
                      BigDecimal textRelevance) {

    public boolean addUpToOne() {
        return requiredSkills.add(preferredSkills).add(experience).add(textRelevance).compareTo(BigDecimal.ONE) == 0;
    }
}
