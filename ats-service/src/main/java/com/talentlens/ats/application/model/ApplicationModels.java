package com.talentlens.ats.application.model;

import java.time.Instant;
import java.util.UUID;

import com.talentlens.ats.domain.Application;
import com.talentlens.ats.domain.ApplicationStage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Request and response bodies of the application endpoints. */
public final class ApplicationModels {

    private ApplicationModels() {
    }

    public record ApplicationRequest(
            @NotNull UUID jobId,
            @NotNull UUID candidateId,
            @Schema(description = "Defaults to the candidate's latest resume, if any") UUID resumeId) {
    }

    public record StageChangeRequest(
            @NotNull ApplicationStage toStage,
            @Schema(description = "Required when rejecting", example = "Strong phone screen")
            @Size(max = 500) String reason) {
    }

    public record NoteRequest(@NotBlank @Size(max = 10_000) String body) {
    }

    public record ApplicationResponse(UUID id, UUID jobId, String jobTitle, UUID candidateId, String candidateName,
                                      UUID resumeId, ApplicationStage stage, String rejectionReason,
                                      Instant appliedAt, Instant updatedAt, long version) {

        public static ApplicationResponse of(Application a) {
            return new ApplicationResponse(a.getId(), a.getJob().getId(), a.getJob().getTitle(),
                    a.getCandidate().getId(), a.getCandidate().getFullName(), a.getResumeId(), a.getStage(),
                    a.getRejectionReason(), a.getAppliedAt(), a.getUpdatedAt(), a.getVersion());
        }
    }

    public record StageHistoryResponse(ApplicationStage fromStage, ApplicationStage toStage, UUID changedBy,
                                       String changedByName, String reason, Instant changedAt) {
    }

    public record NoteResponse(UUID id, UUID authorId, String authorName, String body, Instant createdAt) {
    }
}
