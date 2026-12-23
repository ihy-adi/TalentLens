package com.talentlens.matching.application;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.security.Roles;
import com.talentlens.matching.application.MatchingModels.Page;
import com.talentlens.matching.application.MatchingModels.RankedApplication;
import com.talentlens.matching.application.MatchingModels.RankingResponse;
import com.talentlens.matching.application.MatchingModels.RecomputeResponse;
import com.talentlens.matching.application.MatchingModels.ScoreResponse;
import com.talentlens.matching.application.MatchingModels.WeightsRequest;
import com.talentlens.matching.application.MatchingModels.WeightsResponse;
import com.talentlens.matching.domain.JobProfile;
import com.talentlens.matching.domain.MatchScorer;
import com.talentlens.matching.domain.Stage;
import com.talentlens.matching.domain.Weights;
import com.talentlens.matching.infrastructure.ProfileRepository;
import com.talentlens.matching.infrastructure.ProfileRepository.EffectiveWeights;
import com.talentlens.matching.infrastructure.ScoreRepository;
import com.talentlens.matching.infrastructure.ScoreRepository.Filter;
import com.talentlens.matching.infrastructure.ScoreRepository.Score;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Rankings, scores and weights as the API shows them. Hiring managers see only their own jobs. */
@Service
public class RankingService {

    private final ProfileRepository profiles;
    private final ScoreRepository scores;

    public RankingService(ProfileRepository profiles, ScoreRepository scores) {
        this.profiles = profiles;
        this.scores = scores;
    }

    @Transactional(readOnly = true)
    public RankingResponse rank(UUID jobId, Stage stage, BigDecimal minScore, boolean includeBelowThreshold, int page,
                                int size) {
        requireVisible(jobId);
        Filter filter = new Filter(stage == null ? Stage.ranked() : List.of(stage), minScore, includeBelowThreshold);
        long total = scores.count(jobId, filter);
        List<RankedApplication> content = scores.rank(jobId, filter, size, (long) page * size).stream()
                .map(RankedApplication::of).toList();
        return new RankingResponse(jobId, MatchScorer.VERSION, profiles.findWeights(jobId).weights(), content,
                new Page(page, size, total, (total + size - 1) / size));
    }

    @Transactional(readOnly = true)
    public ScoreResponse score(UUID applicationId) {
        Score score = scores.find(applicationId).filter(found -> isVisible(found.jobId()))
                .orElseThrow(() -> ApiException.notFound("Application", applicationId));
        return ScoreResponse.of(score);
    }

    @Transactional
    public RecomputeResponse recompute(UUID jobId) {
        requireVisible(jobId);
        profiles.lockInputs();
        return new RecomputeResponse(jobId, scores.requestByJob(jobId));
    }

    @Transactional(readOnly = true)
    public WeightsResponse weights(UUID jobId) {
        requireVisible(jobId);
        EffectiveWeights effective = profiles.findWeights(jobId);
        return WeightsResponse.of(effective.weights(), effective.jobSpecific());
    }

    @Transactional
    public WeightsResponse setWeights(UUID jobId, WeightsRequest request) {
        requireVisible(jobId);
        Weights weights = validated(request);
        profiles.lockInputs();
        profiles.saveWeights(jobId, weights, CurrentUser.get().id());
        scores.requestByJob(jobId);
        return WeightsResponse.of(weights, true);
    }

    /** Makes the job follow the global default again. */
    @Transactional
    public void resetWeights(UUID jobId) {
        requireVisible(jobId);
        profiles.lockInputs();
        if (profiles.deleteWeights(jobId)) {
            scores.requestByJob(jobId);
        }
    }

    @Transactional
    public WeightsResponse setDefaultWeights(WeightsRequest request) {
        Weights weights = validated(request);
        profiles.lockInputs();
        profiles.saveWeights(null, weights, CurrentUser.get().id());
        scores.requestByDefaultWeights();
        return WeightsResponse.of(weights, false);
    }

    private static Weights validated(WeightsRequest request) {
        Weights weights = request.toWeights();
        if (!weights.addUpToOne()) {
            throw ApiException.businessRule("invalid-weights", "Invalid weights", "The four weights must add up to 1.");
        }
        return weights;
    }

    /** Hidden jobs answer 404, so their existence is not revealed. */
    private void requireVisible(UUID jobId) {
        if (!isVisible(jobId)) {
            throw ApiException.notFound("Job", jobId);
        }
    }

    private boolean isVisible(UUID jobId) {
        CurrentUser user = CurrentUser.get();
        return profiles.findJob(jobId).filter(job -> canSee(user, job)).isPresent();
    }

    private static boolean canSee(CurrentUser user, JobProfile job) {
        return user.hasAnyRole(Roles.RECRUITER, Roles.ADMIN) || user.id().equals(job.hiringManagerId());
    }
}
