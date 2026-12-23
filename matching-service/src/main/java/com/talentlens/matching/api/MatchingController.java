package com.talentlens.matching.api;

import java.math.BigDecimal;
import java.util.UUID;

import com.talentlens.matching.application.MatchingModels.RankingResponse;
import com.talentlens.matching.application.MatchingModels.RecomputeResponse;
import com.talentlens.matching.application.MatchingModels.ScoreResponse;
import com.talentlens.matching.application.MatchingModels.WeightsRequest;
import com.talentlens.matching.application.MatchingModels.WeightsResponse;
import com.talentlens.matching.application.RankingService;
import com.talentlens.matching.domain.Stage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Matching", description = "Scores are recommendations: nobody is rejected automatically. "
        + "Responses contain IDs only; names come from the ATS service.")
@RestController
@RequestMapping("/api/v1/matching")
public class MatchingController {

    private final RankingService rankings;

    public MatchingController(RankingService rankings) {
        this.rankings = rankings;
    }

    @Operation(summary = "Rank a job's applicants",
            description = "Rejected and withdrawn applications appear only when asked for with `stage`. "
                    + "Applications without a score yet come last. Filters do not change the ranks.")
    @GetMapping("/jobs/{jobId}/rankings")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public RankingResponse rankings(@PathVariable UUID jobId, @RequestParam(required = false) Stage stage,
                                    @RequestParam(required = false) @DecimalMin("0") @DecimalMax("100")
                                    BigDecimal minScore,
                                    @RequestParam(defaultValue = "true") boolean includeBelowThreshold,
                                    @RequestParam(defaultValue = "0") @Min(0) int page,
                                    @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return rankings.rank(jobId, stage, minScore, includeBelowThreshold, page, size);
    }

    @Operation(summary = "Explain one application's score")
    @GetMapping("/applications/{applicationId}/score")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public ScoreResponse score(@PathVariable UUID applicationId) {
        return rankings.score(applicationId);
    }

    @Operation(summary = "Compute all scores of a job again",
            description = "Runs in the background. Scores show the status STALE until they are done.")
    @PostMapping("/jobs/{jobId}/rankings/recompute")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public RecomputeResponse recompute(@PathVariable UUID jobId) {
        return rankings.recompute(jobId);
    }

    @Operation(summary = "Get the weights that apply to a job")
    @GetMapping("/jobs/{jobId}/scoring-weights")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public WeightsResponse weights(@PathVariable UUID jobId) {
        return rankings.weights(jobId);
    }

    @Operation(summary = "Give a job its own weights")
    @PutMapping("/jobs/{jobId}/scoring-weights")
    @PreAuthorize("hasAnyRole('HIRING_MANAGER', 'ADMIN')")
    public WeightsResponse setWeights(@PathVariable UUID jobId, @Valid @RequestBody WeightsRequest request) {
        return rankings.setWeights(jobId, request);
    }

    @Operation(summary = "Return a job to the default weights")
    @DeleteMapping("/jobs/{jobId}/scoring-weights")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('HIRING_MANAGER', 'ADMIN')")
    public void resetWeights(@PathVariable UUID jobId) {
        rankings.resetWeights(jobId);
    }

    @Operation(summary = "Set the default weights", description = "Rescores all jobs without weights of their own.")
    @PutMapping("/scoring-weights/default")
    @PreAuthorize("hasRole('ADMIN')")
    public WeightsResponse setDefaultWeights(@Valid @RequestBody WeightsRequest request) {
        return rankings.setDefaultWeights(request);
    }
}
