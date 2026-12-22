package com.talentlens.resume.domain.parsing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Structured result of parsing one resume.
 *
 * @param anonymizedText        with {@code anonymizedJobTitles}, the only text that may leave this service;
 *                              see {@link Anonymizer}
 * @param highestEducationLevel {@code null} when no education was found
 */
public record ParsedProfile(
        String rawText,
        String anonymizedText,
        List<String> anonymizedJobTitles,
        List<ExtractedSkill> skills,
        BigDecimal totalYearsExperience,
        List<Experience> experience,
        List<Education> education,
        EducationLevel highestEducationLevel,
        String parserVersion) {

    /** @param sourceSection the most reliable section that mentions the skill */
    public record ExtractedSkill(String name, BigDecimal confidence, Section sourceSection, int mentionCount) {
    }

    /** @param endDate last day worked, or {@code null} for a current job */
    public record Experience(String company, String title, LocalDate startDate, LocalDate endDate) {
    }

    public record Education(String institution, String degree, EducationLevel level, String fieldOfStudy,
                            Integer graduationYear) {
    }
}
