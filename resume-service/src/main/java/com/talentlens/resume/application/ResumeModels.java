package com.talentlens.resume.application;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.talentlens.resume.domain.Resume;
import com.talentlens.resume.domain.ResumeStatus;
import com.talentlens.resume.domain.parsing.EducationLevel;
import com.talentlens.resume.domain.parsing.ParsedProfile;

/** Response bodies of the resume endpoints. */
public final class ResumeModels {

    private ResumeModels() {
    }

    /** @param created {@code false} when the candidate already had this exact file */
    public record UploadResult(ResumeResponse resume, boolean created) {
    }

    public record ResumeResponse(UUID id, UUID candidateId, String filename, String contentType, long sizeBytes,
                                 ResumeStatus status, String errorMessage, Instant uploadedAt, Instant parsedAt) {

        public static ResumeResponse of(Resume r) {
            return new ResumeResponse(r.id(), r.candidateId(), r.originalFilename(), r.contentType(), r.sizeBytes(),
                    r.status(), r.errorMessage(), r.uploadedAt(), r.parsedAt());
        }
    }

    public record DownloadResponse(URI url, Instant expiresAt) {
    }

    public record ParsedResumeResponse(UUID resumeId, ResumeStatus status, String parserVersion,
                                       BigDecimal totalYearsExperience, EducationLevel highestEducationLevel,
                                       List<SkillResponse> skills, List<ExperienceResponse> experience,
                                       List<EducationResponse> education) {

        public static ParsedResumeResponse of(Resume resume, ParsedProfile p) {
            return new ParsedResumeResponse(resume.id(), resume.status(), p.parserVersion(),
                    p.totalYearsExperience(), p.highestEducationLevel(),
                    p.skills().stream()
                            .map(s -> new SkillResponse(s.name(), s.confidence(), s.mentionCount())).toList(),
                    p.experience().stream()
                            .map(e -> new ExperienceResponse(e.company(), e.title(), e.startDate(), e.endDate()))
                            .toList(),
                    p.education().stream()
                            .map(e -> new EducationResponse(e.institution(), e.degree(), e.level(), e.fieldOfStudy(),
                                    e.graduationYear()))
                            .toList());
        }
    }

    public record SkillResponse(String name, BigDecimal confidence, int mentionCount) {
    }

    public record ExperienceResponse(String company, String title, LocalDate startDate, LocalDate endDate) {
    }

    public record EducationResponse(String institution, String degree, EducationLevel level, String fieldOfStudy,
                                    Integer graduationYear) {
    }
}
