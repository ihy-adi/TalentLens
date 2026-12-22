package com.talentlens.ats.application.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.talentlens.ats.domain.ApplicationStage;
import com.talentlens.ats.domain.EmploymentType;
import com.talentlens.ats.domain.Job;
import com.talentlens.ats.domain.JobStatus;
import com.talentlens.ats.domain.SkillRequirement;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Request and response bodies of the job endpoints. */
public final class JobModels {

    private JobModels() {
    }

    public record JobRequest(
            @Schema(example = "Senior Backend Engineer") @NotBlank @Size(max = 200) String title,
            @Schema(example = "Platform") @Size(max = 100) String department,
            @Schema(example = "Bengaluru (hybrid)") @Size(max = 200) String location,
            @NotNull EmploymentType employmentType,
            @Schema(example = "We build event-driven services in Java.")
            @NotBlank @Size(max = 20_000) String description,
            @Schema(example = "5") @NotNull @Min(0) @Max(50) Integer minYearsExperience,
            @Schema(description = "Keycloak user ID of the hiring manager") UUID hiringManagerId,
            @NotNull @Size(max = 50) List<@NotNull @Valid JobSkillRequest> skills) {
    }

    public record JobSkillRequest(
            @Schema(example = "Spring Boot", description = "Known skill name or alias")
            @NotBlank @Size(max = 100) String name,
            @NotNull SkillRequirement requirement,
            @Schema(example = "5") @NotNull @Min(1) @Max(5) Integer importance) {
    }

    public record JobSkillResponse(String name, SkillRequirement requirement, int importance) {
    }

    public record JobResponse(UUID id, String title, String department, String location,
                              EmploymentType employmentType, String description, int minYearsExperience,
                              JobStatus status, UUID hiringManagerId, UUID createdBy, Instant publishedAt,
                              Instant createdAt, Instant updatedAt, long version, List<JobSkillResponse> skills) {

        public static JobResponse of(Job job) {
            return new JobResponse(job.getId(), job.getTitle(), job.getDepartment(), job.getLocation(),
                    job.getEmploymentType(), job.getDescription(), job.getMinYearsExperience(), job.getStatus(),
                    job.getHiringManagerId(), job.getCreatedBy(), job.getPublishedAt(), job.getCreatedAt(),
                    job.getUpdatedAt(), job.getVersion(),
                    job.getSkills().stream()
                            .map(s -> new JobSkillResponse(s.getSkillName(), s.getRequirement(), s.getImportance()))
                            .toList());
        }
    }

    public record JobSummary(UUID id, String title, String department, String location,
                             EmploymentType employmentType, int minYearsExperience, JobStatus status,
                             UUID hiringManagerId, Instant publishedAt, Instant createdAt) {

        public static JobSummary of(Job job) {
            return new JobSummary(job.getId(), job.getTitle(), job.getDepartment(), job.getLocation(),
                    job.getEmploymentType(), job.getMinYearsExperience(), job.getStatus(), job.getHiringManagerId(),
                    job.getPublishedAt(), job.getCreatedAt());
        }
    }

    /** Application counts per stage; every stage is present, including empty ones. */
    public record PipelineResponse(UUID jobId, long total,
                                   Map<ApplicationStage, Long> stages) {
    }
}
