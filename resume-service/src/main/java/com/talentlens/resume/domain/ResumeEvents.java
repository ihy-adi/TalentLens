package com.talentlens.resume.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.talentlens.common.events.DomainEvent;
import com.talentlens.common.events.Topics;
import com.talentlens.resume.domain.parsing.EducationLevel;
import com.talentlens.resume.domain.parsing.ParsedProfile;

/** Events published by this service. Record names are the wire {@code eventType}. */
public final class ResumeEvents {

    private ResumeEvents() {
    }

    private interface ResumeEvent extends DomainEvent {

        UUID resumeId();

        @Override
        default String topic() {
            return Topics.RESUME;
        }

        @Override
        default UUID aggregateId() {
            return resumeId();
        }
    }

    public record ResumeUploaded(UUID resumeId, UUID candidateId) implements ResumeEvent {
    }

    /** Carries only anonymized content: no raw text, employers, schools or dates. */
    public record ResumeParsed(UUID resumeId, UUID candidateId, List<String> skills, BigDecimal totalYearsExperience,
                               EducationLevel highestEducationLevel, List<String> jobTitles, String anonymizedText,
                               String parserVersion) implements ResumeEvent {

        public static ResumeParsed of(Resume resume, ParsedProfile profile) {
            return new ResumeParsed(resume.id(), resume.candidateId(),
                    profile.skills().stream().map(ParsedProfile.ExtractedSkill::name).toList(),
                    profile.totalYearsExperience(), profile.highestEducationLevel(),
                    profile.anonymizedJobTitles(), profile.anonymizedText(), profile.parserVersion());
        }
    }

    public record ResumeParsingFailed(UUID resumeId, UUID candidateId, String reason) implements ResumeEvent {
    }
}
