package com.talentlens.matching.application;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.common.tracing.TraceIds;
import com.talentlens.matching.domain.CandidateProfile;
import com.talentlens.matching.domain.JobProfile;
import com.talentlens.matching.domain.MatchResult;
import com.talentlens.matching.domain.MatchScoreComputed;
import com.talentlens.matching.domain.MatchScorer;
import com.talentlens.matching.domain.ScoreStatus;
import com.talentlens.matching.domain.TextMatch;
import com.talentlens.matching.domain.Weights;
import com.talentlens.matching.infrastructure.CandidateIndex;
import com.talentlens.matching.infrastructure.CandidateIndex.IndexMissingException;
import com.talentlens.matching.infrastructure.IndexTasks;
import com.talentlens.matching.infrastructure.IndexTasks.Task;
import com.talentlens.matching.infrastructure.ProfileRepository;
import com.talentlens.matching.infrastructure.ScoreRepository;
import com.talentlens.matching.infrastructure.ScoreRepository.Claim;
import com.talentlens.matching.infrastructure.ScoreRepository.Previous;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keeps the search index in step with the database, then computes the scores that are due. Both queues
 * live in Postgres, so nothing is lost while Elasticsearch is down. Several instances can run at once.
 */
@Component
public class ScoringWorker {

    private static final Logger log = LoggerFactory.getLogger(ScoringWorker.class);
    private static final int BATCH = 100;
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final Duration RETRY = Duration.ofSeconds(5);

    private final CandidateIndex index;
    private final IndexTasks indexTasks;
    private final ProfileRepository profiles;
    private final ScoreRepository scores;
    private final OutboxPublisher outbox;
    private final TransactionTemplate tx;
    private volatile boolean indexReady;

    public ScoringWorker(CandidateIndex index, IndexTasks indexTasks, ProfileRepository profiles,
                         ScoreRepository scores, OutboxPublisher outbox, TransactionTemplate tx) {
        this.index = index;
        this.indexTasks = indexTasks;
        this.profiles = profiles;
        this.scores = scores;
        this.outbox = outbox;
        this.tx = tx;
    }

    /** @return {@code false} when there was nothing to do */
    public boolean runNext() {
        try {
            if (!indexReady) {
                prepareIndex();
                indexReady = true;
            }
            return indexThenScore();
        } catch (IndexMissingException ex) {
            indexReady = false;
            throw ex;
        }
    }

    private void prepareIndex() {
        boolean empty = index.createIfMissing();
        if (!empty && index.newestRevision() > indexTasks.lastRevision()) {
            // The database was reset or restored. The index would refuse its writes as outdated.
            index.drop();
            empty = index.createIfMissing();
        }
        if (empty) {
            log.info("Created the search index; {} profiles to index", indexTasks.requestAll());
        }
    }

    /** A document that cannot be written must not hold up the scores of everyone else. */
    private boolean indexThenScore() {
        RuntimeException failure = null;
        try {
            if (indexNext()) {
                return true;
            }
        } catch (IndexMissingException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            failure = ex;
        }
        boolean scored = scoreNext();
        if (failure != null) {
            throw failure;
        }
        return scored;
    }

    private boolean indexNext() {
        Optional<Task> next = indexTasks.claim(LEASE);
        next.ifPresent(task -> {
            try {
                CandidateProfile candidate = profiles.findCandidates(Set.of(task.candidateId())).get(task.candidateId());
                if (candidate != null && candidate.readable()) {
                    index.save(candidate, task.revision());
                } else {
                    index.delete(task.candidateId(), task.revision());
                }
                indexTasks.complete(task);
            } catch (RuntimeException ex) {
                indexTasks.retryLater(task, RETRY);
                throw ex;
            }
        });
        return next.isPresent();
    }

    private boolean scoreNext() {
        List<Claim> claims = scores.claim(BATCH, LEASE);
        if (claims.isEmpty()) {
            return false;
        }
        try {
            // A resume may have arrived while the claim was made; its document has to be written first.
            Set<UUID> pending = indexTasks.pending(claims.stream().map(Claim::candidateId).toList());
            claims.stream().filter(claim -> pending.contains(claim.candidateId()))
                    .forEach(claim -> scores.retryLater(claim, Duration.ZERO));
            List<Claim> ready = claims.stream().filter(claim -> !pending.contains(claim.candidateId())).toList();
            if (!ready.isEmpty()) {
                score(ready);
            }
        } catch (RuntimeException ex) {
            claims.forEach(claim -> scores.retryLater(claim, RETRY));
            throw ex;
        }
        return true;
    }

    /** The claims are of one job. Inputs are read after claiming, so any later change invalidates the claim. */
    private void score(List<Claim> claims) {
        JobProfile job = profiles.findJob(claims.getFirst().jobId()).orElseThrow();
        Weights weights = profiles.findWeights(job.jobId()).weights();
        Map<UUID, CandidateProfile> candidates = profiles.findCandidates(
                claims.stream().map(Claim::candidateId).collect(Collectors.toSet()));

        List<UUID> readable = candidates.values().stream().filter(CandidateProfile::readable)
                .map(CandidateProfile::candidateId).toList();
        List<String> terms = readable.isEmpty() ? List.of() : index.keyTerms(job.description());
        Map<UUID, Integer> matched = readable.isEmpty() ? Map.of() : index.countTerms(readable, terms);

        for (Claim claim : claims) {
            CandidateProfile candidate = candidates.get(claim.candidateId());
            if (candidate == null) {
                saveUnscored(claim, ScoreStatus.PENDING_RESUME, "Waiting for a parsed resume.");
            } else if (!candidate.readable()) {
                saveUnscored(claim, ScoreStatus.FAILED,
                        "The resume could not be read. Review it by hand or upload another file.");
            } else if (!matched.containsKey(claim.candidateId())) {
                // The document disappeared from the index: write it again, then score.
                indexTasks.request(claim.candidateId());
                scores.retryLater(claim, Duration.ZERO);
            } else {
                TextMatch text = new TextMatch(matched.get(claim.candidateId()), terms.size());
                save(claim, MatchScorer.score(job, candidate, text, weights), candidate.resumeId(), job.version());
            }
        }
    }

    private void save(Claim claim, MatchResult result, UUID resumeId, long jobVersion) {
        tx.executeWithoutResult(status -> scores.lockForSave(claim).ifPresent(previous -> {
            scores.saveResult(claim, result, resumeId, jobVersion, MatchScorer.VERSION);
            if (isNews(previous, result)) {
                TraceIds.run(claim.traceId(), () -> outbox.publish(new MatchScoreComputed(claim.applicationId(),
                        claim.jobId(), result.totalScore(), MatchScorer.VERSION)));
            }
        }));
    }

    private void saveUnscored(Claim claim, ScoreStatus newStatus, String reason) {
        tx.executeWithoutResult(status -> scores.lockForSave(claim)
                .ifPresent(previous -> scores.saveUnscored(claim, newStatus, reason)));
    }

    private static boolean isNews(Previous previous, MatchResult result) {
        return previous.totalScore() == null || previous.totalScore().compareTo(result.totalScore()) != 0
                || !MatchScorer.VERSION.equals(previous.algorithmVersion());
    }
}
