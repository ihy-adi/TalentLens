package com.talentlens.matching.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Anonymized profile of a candidate's newest readable resume.
 *
 * @param readable {@code false} when no resume of the candidate could be parsed; the rest is then empty
 */
public record CandidateProfile(UUID candidateId, UUID resumeId, boolean readable, List<String> skills,
                               BigDecimal totalYearsExperience, String highestEducationLevel, List<String> jobTitles,
                               String anonymizedText, String parserVersion) {
}
