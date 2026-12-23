package com.talentlens.matching.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.talentlens.matching.domain.MatchResult;
import com.talentlens.matching.domain.ScoreStatus;
import com.talentlens.matching.domain.Stage;
import com.talentlens.matching.domain.Weights;
import com.talentlens.matching.infrastructure.ScoreRepository.Score;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;

/** Request and response bodies. */
public final class MatchingModels {

    private MatchingModels() {
    }

    public record RankingResponse(UUID jobId, String algorithmVersion, Weights weights, List<RankedApplication> content,
                                  Page page) {
    }

    public record Page(int number, int size, long totalElements, long totalPages) {
    }

    public record RankedApplication(
            @Schema(description = "Equal scores share a rank; null without a score or when rejected or withdrawn") Long rank,
            UUID applicationId, UUID candidateId, Stage stage,
            @Schema(example = "84.3") BigDecimal totalScore, ScoreStatus status,
            @Schema(description = "Misses more than half of the required skills. A hint, never a rejection.")
            boolean belowThreshold,
            @Schema(example = "[\"Matches 4 of 5 required skills (missing: kubernetes).\"]") List<String> topReasons) {

        static RankedApplication of(Score score) {
            return new RankedApplication(score.position(), score.applicationId(), score.candidateId(), score.stage(),
                    score.totalScore(), score.status(), score.belowThreshold(),
                    score.explanation().stream().limit(2).toList());
        }
    }

    public record ScoreResponse(UUID applicationId, UUID jobId, UUID candidateId, Stage stage, ScoreStatus status,
                                BigDecimal totalScore, boolean belowThreshold, MatchResult.Components components,
                                List<String> explanation,
                                @Schema(description = "Resume the score is based on") UUID resumeId,
                                @Schema(description = "Version of the job the score is based on") Long jobVersion,
                                String algorithmVersion, Instant computedAt) {

        static ScoreResponse of(Score s) {
            return new ScoreResponse(s.applicationId(), s.jobId(), s.candidateId(), s.stage(), s.status(),
                    s.totalScore(), s.belowThreshold(), s.components(), s.explanation(), s.resumeId(), s.jobVersion(),
                    s.algorithmVersion(), s.computedAt());
        }
    }

    public record RecomputeResponse(UUID jobId,
                                    @Schema(description = "Applications waiting to be scored again") int requested) {
    }

    @Schema(description = "Four weights that add up to 1, with at most three decimals")
    public record WeightsRequest(
            @Schema(example = "0.5") @NotNull @DecimalMin("0") @DecimalMax("1") @Digits(integer = 1, fraction = 3)
            BigDecimal requiredSkills,
            @Schema(example = "0.15") @NotNull @DecimalMin("0") @DecimalMax("1") @Digits(integer = 1, fraction = 3)
            BigDecimal preferredSkills,
            @Schema(example = "0.2") @NotNull @DecimalMin("0") @DecimalMax("1") @Digits(integer = 1, fraction = 3)
            BigDecimal experience,
            @Schema(example = "0.15") @NotNull @DecimalMin("0") @DecimalMax("1") @Digits(integer = 1, fraction = 3)
            BigDecimal textRelevance) {

        Weights toWeights() {
            return new Weights(requiredSkills, preferredSkills, experience, textRelevance);
        }
    }

    public record WeightsResponse(BigDecimal requiredSkills, BigDecimal preferredSkills, BigDecimal experience,
                                  BigDecimal textRelevance,
                                  @Schema(description = "false when the global default applies") boolean jobSpecific) {

        static WeightsResponse of(Weights w, boolean jobSpecific) {
            return new WeightsResponse(w.requiredSkills(), w.preferredSkills(), w.experience(), w.textRelevance(),
                    jobSpecific);
        }
    }
}
