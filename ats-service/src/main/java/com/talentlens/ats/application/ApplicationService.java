package com.talentlens.ats.application;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.talentlens.ats.application.model.ApplicationModels.ApplicationRequest;
import com.talentlens.ats.application.model.ApplicationModels.ApplicationResponse;
import com.talentlens.ats.application.model.ApplicationModels.NoteResponse;
import com.talentlens.ats.application.model.ApplicationModels.StageHistoryResponse;
import com.talentlens.ats.domain.Application;
import com.talentlens.ats.domain.ApplicationStage;
import com.talentlens.ats.domain.AtsEvents.ApplicationStageChanged;
import com.talentlens.ats.domain.AtsEvents.ApplicationSubmitted;
import com.talentlens.ats.domain.Candidate;
import com.talentlens.ats.domain.Job;
import com.talentlens.ats.domain.Note;
import com.talentlens.ats.domain.StageHistory;
import com.talentlens.ats.infrastructure.ApplicationRepository;
import com.talentlens.ats.infrastructure.CandidateRepository;
import com.talentlens.ats.infrastructure.JobRepository;
import com.talentlens.ats.infrastructure.NoteRepository;
import com.talentlens.ats.infrastructure.Specs;
import com.talentlens.ats.infrastructure.StageHistoryRepository;
import com.talentlens.ats.infrastructure.UserDirectory;
import com.talentlens.common.error.ApiException;
import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.web.ETags;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class ApplicationService {

    private final ApplicationRepository applications;
    private final JobRepository jobs;
    private final CandidateRepository candidates;
    private final StageHistoryRepository history;
    private final NoteRepository notes;
    private final UserDirectory users;
    private final OutboxPublisher outbox;

    public ApplicationService(ApplicationRepository applications, JobRepository jobs,
                              CandidateRepository candidates, StageHistoryRepository history,
                              NoteRepository notes, UserDirectory users, OutboxPublisher outbox) {
        this.applications = applications;
        this.jobs = jobs;
        this.candidates = candidates;
        this.history = history;
        this.notes = notes;
        this.users = users;
        this.outbox = outbox;
    }

    public ApplicationResponse submit(ApplicationRequest request) {
        CurrentUser user = CurrentUser.get();
        Job job = jobs.findForApplying(request.jobId())
                .orElseThrow(() -> ApiException.notFound("Job", request.jobId()));
        Candidate candidate = candidates.findById(request.candidateId())
                .orElseThrow(() -> ApiException.notFound("Candidate", request.candidateId()));
        if (applications.existsByJobIdAndCandidateId(job.getId(), candidate.getId())) {
            throw ApiException.conflict("Application already exists", "This candidate already applied to this job.");
        }

        UUID resumeId = request.resumeId() != null ? request.resumeId() : candidate.getLatestResumeId();
        Application application = applications.save(new Application(job, candidate, resumeId));
        users.record(user);
        history.save(application.initialHistory(user));
        candidate.recordActivity();
        applications.flush();
        outbox.publish(new ApplicationSubmitted(application.getId(), job.getId(), candidate.getId(), resumeId,
                application.getAppliedAt(), application.getVersion()));
        return ApplicationResponse.of(application);
    }

    @Transactional(readOnly = true)
    public Page<ApplicationResponse> list(UUID jobId, ApplicationStage stage, UUID candidateId, Pageable pageable) {
        Specification<Application> filter = Specification.allOf(List.of(
                Specs.applicationJob(jobId),
                Specs.equal("stage", stage),
                Specs.applicationCandidate(candidateId),
                Specs.applicationHiringManager(AccessPolicy.applicationManagerFilter(CurrentUser.get()))));
        return applications.findAll(filter, pageable).map(ApplicationResponse::of);
    }

    @Transactional(readOnly = true)
    public ApplicationResponse get(UUID applicationId) {
        return ApplicationResponse.of(visible(applicationId));
    }

    public ApplicationResponse moveTo(UUID applicationId, ApplicationStage target, String reason, String ifMatch) {
        CurrentUser user = CurrentUser.get();
        Application application = visible(applicationId);
        ETags.requireMatch(ifMatch, application.getVersion());
        StageHistory move = application.moveTo(target, user, reason);
        users.record(user);
        history.save(move);
        application.getCandidate().recordActivity();
        applications.flush();
        outbox.publish(new ApplicationStageChanged(applicationId, application.getJob().getId(), move.getFromStage(),
                move.getToStage(), move.getChangedAt(), application.getVersion()));
        return ApplicationResponse.of(application);
    }

    @Transactional(readOnly = true)
    public List<StageHistoryResponse> history(UUID applicationId) {
        visible(applicationId);
        List<StageHistory> entries = history.findByApplicationIdOrderByChangedAtAscIdAsc(applicationId);
        Map<UUID, String> names = users.displayNames(entries.stream().map(StageHistory::getChangedBy).toList());
        return entries.stream()
                .map(e -> new StageHistoryResponse(e.getFromStage(), e.getToStage(), e.getChangedBy(),
                        names.get(e.getChangedBy()), e.getReason(), e.getChangedAt()))
                .toList();
    }

    public NoteResponse addNote(UUID applicationId, String body) {
        CurrentUser user = CurrentUser.get();
        Application application = visible(applicationId);
        users.record(user);
        Note note = notes.save(new Note(application, user.id(), body));
        application.getCandidate().recordActivity();
        return new NoteResponse(note.getId(), user.id(), user.displayName(), note.getBody(), note.getCreatedAt());
    }

    @Transactional(readOnly = true)
    public List<NoteResponse> notes(UUID applicationId) {
        visible(applicationId);
        List<Note> entries = notes.findByApplicationIdOrderByCreatedAtAscIdAsc(applicationId);
        Map<UUID, String> names = users.displayNames(entries.stream().map(Note::getAuthorId).toList());
        return entries.stream()
                .map(n -> new NoteResponse(n.getId(), n.getAuthorId(), names.get(n.getAuthorId()), n.getBody(),
                        n.getCreatedAt()))
                .toList();
    }

    private Application visible(UUID applicationId) {
        CurrentUser user = CurrentUser.get();
        return applications.findWithJobAndCandidateById(applicationId)
                .filter(application -> AccessPolicy.canManageJob(user, application.getJob()))
                .orElseThrow(() -> ApiException.notFound("Application", applicationId));
    }
}
