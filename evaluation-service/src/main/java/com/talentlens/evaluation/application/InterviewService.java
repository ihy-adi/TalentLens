package com.talentlens.evaluation.application;

import java.util.List;
import java.util.UUID;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.ids.Uuids;
import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.security.Roles;
import com.talentlens.evaluation.application.EvaluationModels.InterviewChange;
import com.talentlens.evaluation.application.EvaluationModels.InterviewList;
import com.talentlens.evaluation.application.EvaluationModels.InterviewRequest;
import com.talentlens.evaluation.application.EvaluationModels.InterviewResponse;
import com.talentlens.evaluation.application.EvaluationModels.Page;
import com.talentlens.evaluation.domain.EvaluationEvents.InterviewCancelled;
import com.talentlens.evaluation.domain.EvaluationEvents.InterviewScheduled;
import com.talentlens.evaluation.domain.Interview;
import com.talentlens.evaluation.domain.InterviewStatus;
import com.talentlens.evaluation.domain.ScorecardTemplate;
import com.talentlens.evaluation.infrastructure.ApplicationRefs;
import com.talentlens.evaluation.infrastructure.ApplicationRefs.ApplicationRef;
import com.talentlens.evaluation.infrastructure.InterviewRepository;
import com.talentlens.evaluation.infrastructure.InterviewRepository.Filter;
import com.talentlens.evaluation.infrastructure.TemplateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class InterviewService {

    private final InterviewRepository interviews;
    private final TemplateRepository templates;
    private final ApplicationRefs refs;
    private final AccessPolicy access;
    private final OutboxPublisher outbox;

    public InterviewService(InterviewRepository interviews, TemplateRepository templates, ApplicationRefs refs,
                            AccessPolicy access, OutboxPublisher outbox) {
        this.interviews = interviews;
        this.templates = templates;
        this.refs = refs;
        this.access = access;
        this.outbox = outbox;
    }

    public InterviewResponse schedule(InterviewRequest request) {
        ApplicationRef application = lock(request.applicationId());
        if (!application.isActive()) {
            throw ApiException.businessRule("application-not-active", "Application is not active",
                    "The application is " + application.stage() + "; no more interviews can be scheduled.");
        }
        refs.lockJob(application.jobId());
        ScorecardTemplate template = templates.findCurrent(application.jobId())
                .orElseThrow(() -> ApiException.businessRule("scorecard-template-missing", "No scorecard template",
                        "Create a scorecard template for the job before scheduling interviews."));
        Interview interview = new Interview(Uuids.v7(), application.applicationId(), application.jobId(),
                application.candidateId(), null, request.interviewerId(), request.interviewType(),
                request.scheduledAt(), InterviewStatus.SCHEDULED);
        interviews.insert(interview, Uuids.v7(), template.id(), CurrentUser.get().id());
        outbox.publish(new InterviewScheduled(interview.id(), interview.applicationId(), interview.candidateId(),
                interview.interviewerId()));
        return response(interview.id());
    }

    public InterviewResponse change(UUID interviewId, InterviewChange change) {
        if (change.status() != null && change.status() != InterviewStatus.CANCELLED) {
            throw ApiException.businessRule("invalid-interview-status", "Invalid interview status",
                    "Only CANCELLED can be set; submitting the scorecard completes an interview.");
        }
        Interview interview = lockedInterview(interviewId);
        interview.requireScheduled();
        if (change.scheduledAt() != null) {
            interviews.reschedule(interviewId, change.scheduledAt());
        }
        if (change.status() != null) {
            interviews.changeStatus(interviewId, InterviewStatus.CANCELLED);
            outbox.publish(new InterviewCancelled(interviewId, interview.applicationId(), interview.candidateId(),
                    interview.interviewerId()));
        }
        return response(interviewId);
    }

    @Transactional(readOnly = true)
    public InterviewResponse get(UUID interviewId) {
        CurrentUser user = CurrentUser.get();
        return interviews.find(interviewId)
                .filter(row -> row.interview().interviewerId().equals(user.id())
                        || access.oversees(user, row.interview().jobId()))
                .map(InterviewResponse::of)
                .orElseThrow(() -> ApiException.notFound("Interview", interviewId));
    }

    /** Interviewers get their own interviews; hiring managers also those on their jobs, unless {@code mine}. */
    @Transactional(readOnly = true)
    public InterviewList list(UUID applicationId, boolean mine, int page, int size) {
        CurrentUser user = CurrentUser.get();
        boolean all = user.hasAnyRole(Roles.RECRUITER, Roles.ADMIN);
        boolean manager = user.hasAnyRole(Roles.HIRING_MANAGER);
        Filter filter = new Filter(applicationId, mine || !all && !manager ? user.id() : null,
                mine || all || !manager ? null : user.id());
        long total = interviews.count(filter);
        List<InterviewResponse> content = interviews.list(filter, size, (long) page * size).stream()
                .map(InterviewResponse::of).toList();
        return new InterviewList(content, new Page(page, size, total, (total + size - 1) / size));
    }

    private ApplicationRef lock(UUID applicationId) {
        access.overseenApplication(applicationId);
        return refs.lockApplication(applicationId)
                .orElseThrow(() -> ApiException.notFound("Application", applicationId));
    }

    /** Read again under the lock: a scorecard may have been submitted in between. */
    private Interview lockedInterview(UUID interviewId) {
        Interview interview = interviews.find(interviewId).map(InterviewRepository.InterviewRow::interview)
                .filter(found -> access.oversees(CurrentUser.get(), found.jobId()))
                .orElseThrow(() -> ApiException.notFound("Interview", interviewId));
        refs.lockApplication(interview.applicationId());
        return interviews.find(interviewId).map(InterviewRepository.InterviewRow::interview)
                .orElseThrow(() -> ApiException.notFound("Interview", interviewId));
    }

    private InterviewResponse response(UUID interviewId) {
        return InterviewResponse.of(interviews.find(interviewId).orElseThrow());
    }
}
