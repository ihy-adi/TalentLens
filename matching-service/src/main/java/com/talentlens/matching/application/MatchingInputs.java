package com.talentlens.matching.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.talentlens.matching.domain.CandidateProfile;
import com.talentlens.matching.domain.JobProfile;
import com.talentlens.matching.domain.Stage;
import com.talentlens.matching.infrastructure.IndexTasks;
import com.talentlens.matching.infrastructure.ProfileRepository;
import com.talentlens.matching.infrastructure.ScoreRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies changes from other services and requests the scores they affect. Events of different
 * topics arrive in any order; {@link ScoringWorker} scores an application once its job is known.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class MatchingInputs {

    private final ProfileRepository profiles;
    private final ScoreRepository scores;
    private final IndexTasks indexTasks;

    public MatchingInputs(ProfileRepository profiles, ScoreRepository scores, IndexTasks indexTasks) {
        this.profiles = profiles;
        this.scores = scores;
        this.indexTasks = indexTasks;
    }

    public void jobChanged(JobProfile job) {
        profiles.lockInputs();
        Optional<JobProfile> known = profiles.findJob(job.jobId());
        if (known.isPresent() && known.get().version() >= job.version()) {
            return;
        }
        profiles.saveJob(job);
        if (known.isEmpty() || !known.get().scoresLike(job)) {
            scores.requestByJob(job.jobId());
        }
    }

    public void applied(UUID applicationId, UUID jobId, UUID candidateId, Instant appliedAt, long version) {
        profiles.lockInputs();
        if (!profiles.isErased(candidateId)) {
            scores.addApplication(applicationId, jobId, candidateId, appliedAt, version);
        }
    }

    public void stageChanged(UUID applicationId, Stage stage, long version) {
        scores.changeStage(applicationId, stage, version);
    }

    public void resumeProcessed(CandidateProfile candidate) {
        profiles.lockInputs();
        if (profiles.isErased(candidate.candidateId()) || !profiles.saveCandidate(candidate)) {
            return;
        }
        if (candidate.readable()) {
            indexTasks.request(candidate.candidateId());
        }
        scores.requestByCandidate(candidate.candidateId());
    }

    public void candidateErased(UUID candidateId) {
        profiles.lockInputs();
        scores.deleteByCandidate(candidateId);
        profiles.eraseCandidate(candidateId);
        indexTasks.request(candidateId);
    }
}
