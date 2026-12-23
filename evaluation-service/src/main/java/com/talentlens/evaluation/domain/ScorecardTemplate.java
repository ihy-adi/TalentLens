package com.talentlens.evaluation.domain;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.talentlens.common.error.ApiException;

/** What interviewers rate for a job. Weights add up to 1, so a scorecard's score stays between 1 and 4. */
public record ScorecardTemplate(UUID id, UUID jobId, int version, String name, List<Competency> competencies) {

    public ScorecardTemplate {
        competencies = List.copyOf(competencies);
    }

    /** Checked when a template is saved, not when it is read back. */
    public void validate() {
        BigDecimal sum = competencies.stream().map(Competency::weight).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(BigDecimal.ONE) != 0) {
            throw ApiException.businessRule("invalid-weights", "Invalid weights",
                    "The competency weights must add up to 1; they add up to " + sum.toPlainString() + ".");
        }
        Set<String> names = new HashSet<>();
        for (Competency competency : competencies) {
            if (!names.add(competency.name().toLowerCase(Locale.ROOT))) {
                throw ApiException.businessRule("duplicate-competency", "Duplicate competency",
                        "Competency '" + competency.name() + "' is listed more than once.");
            }
        }
    }
}
