package com.talentlens.evaluation.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.talentlens.evaluation.domain.Competency;
import com.talentlens.evaluation.domain.EvaluationSummary;
import com.talentlens.evaluation.domain.Interview;
import com.talentlens.evaluation.domain.InterviewStatus;
import com.talentlens.evaluation.domain.InterviewType;
import com.talentlens.evaluation.domain.Rating;
import com.talentlens.evaluation.domain.Recommendation;
import com.talentlens.evaluation.domain.Scorecard;
import com.talentlens.evaluation.domain.ScorecardStatus;
import com.talentlens.evaluation.domain.ScorecardTemplate;
import com.talentlens.evaluation.infrastructure.InterviewRepository.InterviewRow;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Request and response bodies. */
public final class EvaluationModels {

    private EvaluationModels() {
    }

    public record TemplateRequest(@NotBlank @Size(max = 200) @Schema(example = "Backend interview") String name,
                                  @NotEmpty @Size(max = 10) List<@Valid @NotNull CompetencyRequest> competencies) {
    }

    public record CompetencyRequest(@NotBlank @Size(max = 100) @Schema(example = "Problem solving") String name,
                                    @Size(max = 2000) String description,
                                    @Schema(example = "1: needs constant help. 4: finds and compares several solutions.")
                                    @Size(max = 2000) String ratingGuide,
                                    @Schema(description = "All weights add up to 1", example = "0.4")
                                    @NotNull @DecimalMin("0.001") @DecimalMax("1") @Digits(integer = 1, fraction = 3)
                                    BigDecimal weight) {
    }

    public record TemplateResponse(UUID id, UUID jobId, int version, String name, List<Competency> competencies) {

        static TemplateResponse of(ScorecardTemplate t) {
            return new TemplateResponse(t.id(), t.jobId(), t.version(), t.name(), t.competencies());
        }
    }

    public record InterviewRequest(@NotNull UUID applicationId,
                                   @Schema(description = "Keycloak user ID") @NotNull UUID interviewerId,
                                   @NotNull InterviewType interviewType, @NotNull Instant scheduledAt) {
    }

    public record InterviewChange(Instant scheduledAt,
                                  @Schema(description = "Only CANCELLED can be set", allowableValues = "CANCELLED")
                                  InterviewStatus status) {
    }

    public record InterviewResponse(UUID id, UUID applicationId, UUID jobId, UUID candidateId, UUID resumeId,
                                    UUID interviewerId, InterviewType interviewType, Instant scheduledAt,
                                    InterviewStatus status, UUID scorecardId, ScorecardStatus scorecardStatus) {

        static InterviewResponse of(InterviewRow row) {
            Interview i = row.interview();
            return new InterviewResponse(i.id(), i.applicationId(), i.jobId(), i.candidateId(), i.resumeId(),
                    i.interviewerId(), i.type(), i.scheduledAt(), i.status(), row.scorecardId(), row.scorecardStatus());
        }
    }

    public record InterviewList(List<InterviewResponse> content, Page page) {
    }

    public record Page(int number, int size, long totalElements, long totalPages) {
    }

    /** Replaces the whole draft. Anything may still be missing; submitting checks that. */
    public record ScorecardRequest(@NotNull @Size(max = 10) List<@Valid @NotNull RatingRequest> ratings,
                                   Recommendation recommendation, @Size(max = 5000) String summary) {
    }

    public record RatingRequest(@NotNull UUID competencyId,
                                @Schema(description = "1 strong no, 2 no, 3 yes, 4 strong yes")
                                @NotNull @Min(1) @Max(4) Integer rating,
                                @Schema(example = "Explained the trade-offs of an idempotent consumer clearly.")
                                @Size(max = 5000) String evidence) {

        Rating toRating() {
            return new Rating(competencyId, rating, evidence);
        }
    }

    public record ScorecardResponse(UUID id, UUID interviewId, UUID applicationId, UUID interviewerId,
                                    InterviewType interviewType, ScorecardStatus status, List<Competency> competencies,
                                    List<Rating> ratings, Recommendation recommendation, String summary,
                                    BigDecimal score, Instant submittedAt, long version) {

        static ScorecardResponse of(Scorecard s) {
            Interview i = s.interview();
            return new ScorecardResponse(s.id(), i.id(), i.applicationId(), i.interviewerId(), i.type(), s.status(),
                    s.template().competencies(), s.ratings(), s.recommendation(), s.summary(), s.score(),
                    s.submittedAt(), s.version());
        }
    }

    public record SummaryResponse(UUID applicationId, int submittedCount, int pendingCount, BigDecimal weightedAverage,
                                  Map<String, BigDecimal> competencyAverages,
                                  Map<Recommendation, Integer> recommendationCounts,
                                  @Schema(description = "Hold a debrief instead of relying on the average")
                                  boolean highDisagreement) {

        static SummaryResponse of(UUID applicationId, EvaluationSummary s) {
            return new SummaryResponse(applicationId, s.submittedCount(), s.pendingCount(), s.weightedAverage(),
                    s.competencyAverages(), s.recommendationCounts(), s.highDisagreement());
        }
    }
}
