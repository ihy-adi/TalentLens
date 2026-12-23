package com.talentlens.matching.domain;

import java.math.BigDecimal;
import java.util.List;

/**
 * A score with everything needed to explain and reproduce it: the total follows from the stored
 * component scores and weights alone.
 */
public record MatchResult(BigDecimal totalScore, boolean belowThreshold, Components components,
                          List<String> explanation) {

    public record Components(Skills requiredSkills, Skills preferredSkills, Experience experience, Text textRelevance) {
    }

    /**
     * {@code score} is 0 to 1, or {@code null} when the job asks for nothing here. {@code weight} is the weight
     * actually used, after such components gave theirs to the others.
     */
    public record Skills(BigDecimal score, BigDecimal weight, List<String> matched, List<String> missing) {
    }

    public record Experience(BigDecimal score, BigDecimal weight, BigDecimal candidateYears, int requiredYears) {
    }

    public record Text(BigDecimal score, BigDecimal weight, int matchedTerms, int totalTerms) {
    }
}
