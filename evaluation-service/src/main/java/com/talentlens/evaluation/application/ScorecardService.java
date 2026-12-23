package com.talentlens.evaluation.application;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.error.ProblemTypes;
import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.web.ETags;
import com.talentlens.evaluation.application.EvaluationModels.RatingRequest;
import com.talentlens.evaluation.application.EvaluationModels.ScorecardRequest;
import com.talentlens.evaluation.application.EvaluationModels.ScorecardResponse;
import com.talentlens.evaluation.application.EvaluationModels.SummaryResponse;
import com.talentlens.evaluation.domain.EvaluationEvents.EvaluationSummaryUpdated;
import com.talentlens.evaluation.domain.EvaluationEvents.ScorecardSubmitted;
import com.talentlens.evaluation.domain.EvaluationSummary;
import com.talentlens.evaluation.domain.InterviewStatus;
import com.talentlens.evaluation.domain.Scorecard;
import com.talentlens.evaluation.infrastructure.ApplicationRefs;
import com.talentlens.evaluation.infrastructure.ApplicationRefs.ApplicationRef;
import com.talentlens.evaluation.infrastructure.InterviewRepository;
import com.talentlens.evaluation.infrastructure.InterviewRepository.Assignment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Drafts belong to their interviewer alone. Submitted scorecards can be read by those who oversee the job
 * and, under the blind rule, by interviewers of the same application who have submitted their own.
 */
@Service
@Transactional
public class ScorecardService {

    private final InterviewRepository interviews;
    private final ApplicationRefs refs;
    private final AccessPolicy access;
    private final OutboxPublisher outbox;

    public ScorecardService(InterviewRepository interviews, ApplicationRefs refs, AccessPolicy access,
                            OutboxPublisher outbox) {
        this.interviews = interviews;
        this.refs = refs;
        this.access = access;
        this.outbox = outbox;
    }

    @Transactional(readOnly = true)
    public ScorecardResponse get(UUID scorecardId) {
        CurrentUser user = CurrentUser.get();
        Scorecard scorecard = interviews.findScorecard(scorecardId).orElseThrow(() -> notFound(scorecardId));
        if (!isOwner(user, scorecard)) {
            if (!mayReadSubmitted(user, scorecard.interview().applicationId(), scorecard.interview().jobId())
                    || !scorecard.isSubmitted()) {
                throw notFound(scorecardId);
            }
        }
        return ScorecardResponse.of(scorecard);
    }

    public ScorecardResponse saveDraft(UUID scorecardId, ScorecardRequest request, String ifMatch) {
        Scorecard draft = lockedOwn(scorecardId, ifMatch).withDraft(
                request.ratings().stream().map(RatingRequest::toRating).toList(), request.recommendation(),
                request.summary());
        interviews.save(draft);
        return ScorecardResponse.of(interviews.findScorecard(scorecardId).orElseThrow());
    }

    public ScorecardResponse submit(UUID scorecardId, String ifMatch) {
        // Postgres keeps microseconds; the response should show the stored value.
        Scorecard submitted = lockedOwn(scorecardId, ifMatch).submit(Instant.now().truncatedTo(ChronoUnit.MICROS));
        UUID applicationId = submitted.interview().applicationId();
        interviews.save(submitted);
        interviews.changeStatus(submitted.interview().id(), InterviewStatus.COMPLETED);
        outbox.publish(new ScorecardSubmitted(scorecardId, applicationId, submitted.interview().interviewerId(),
                submitted.recommendation()));
        EvaluationSummary summary = summarize(applicationId);
        outbox.publish(new EvaluationSummaryUpdated(applicationId, summary.weightedAverage(),
                summary.highDisagreement()));
        return ScorecardResponse.of(submitted);
    }

    @Transactional(readOnly = true)
    public List<ScorecardResponse> submitted(UUID applicationId) {
        ApplicationRef application = refs.findApplication(applicationId)
                .filter(found -> mayReadSubmitted(CurrentUser.get(), applicationId, found.jobId()))
                .orElseThrow(() -> ApiException.notFound("Application", applicationId));
        return interviews.findSubmitted(application.applicationId()).stream().map(ScorecardResponse::of).toList();
    }

    @Transactional(readOnly = true)
    public SummaryResponse summary(UUID applicationId) {
        access.overseenApplication(applicationId);
        return SummaryResponse.of(applicationId, summarize(applicationId));
    }

    private EvaluationSummary summarize(UUID applicationId) {
        return EvaluationSummary.of(interviews.findSubmitted(applicationId), interviews.countPending(applicationId));
    }

    /**
     * @return {@code false} when the caller has nothing to do with the application
     * @throws ApiException 403 for interviewers who still have to submit their own scorecard
     */
    private boolean mayReadSubmitted(CurrentUser user, UUID applicationId, UUID jobId) {
        if (access.oversees(user, jobId)) {
            return true;
        }
        Assignment assignment = interviews.findAssignment(applicationId, user.id());
        if (assignment.exists() && !assignment.mayReadOthers()) {
            throw new ApiException(HttpStatus.FORBIDDEN, ProblemTypes.of("blind-feedback"), "Submit your own first",
                    "You can read other scorecards after submitting all of your own for this application.");
        }
        return assignment.exists();
    }

    /** Locks the application, then reads: scorecards of one application are submitted one after another. */
    private Scorecard lockedOwn(UUID scorecardId, String ifMatch) {
        CurrentUser user = CurrentUser.get();
        Scorecard found = interviews.findScorecard(scorecardId).filter(scorecard -> isOwner(user, scorecard))
                .orElseThrow(() -> notFound(scorecardId));
        refs.lockApplication(found.interview().applicationId());
        Scorecard scorecard = interviews.findScorecard(scorecardId).orElseThrow(() -> notFound(scorecardId));
        ETags.requireMatch(ifMatch, scorecard.version());
        return scorecard;
    }

    private static boolean isOwner(CurrentUser user, Scorecard scorecard) {
        return scorecard.interview().interviewerId().equals(user.id());
    }

    private static ApiException notFound(UUID scorecardId) {
        return ApiException.notFound("Scorecard", scorecardId);
    }
}
