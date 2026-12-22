package com.talentlens.ats.domain;

import java.time.Instant;
import java.util.UUID;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.security.CurrentUser;
import com.talentlens.common.security.Roles;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.security.access.AccessDeniedException;

/** One candidate's application to one job. */
@Entity
@Table(name = "application")
public class Application extends AuditedEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_id", nullable = false, updatable = false)
    private Job job;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "candidate_id", nullable = false, updatable = false)
    private Candidate candidate;

    private UUID resumeId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private ApplicationStage stage = ApplicationStage.APPLIED;

    private String rejectionReason;

    @Column(nullable = false, updatable = false)
    private Instant appliedAt = Instant.now();

    @Version
    private Long version;

    protected Application() {
    }

    public Application(Job job, Candidate candidate, UUID resumeId) {
        if (job.getStatus() != JobStatus.OPEN) {
            throw ApiException.businessRule("job-not-open", "Job is not open",
                    "Applications are only accepted for OPEN jobs; this job is " + job.getStatus() + ".");
        }
        this.job = job;
        this.candidate = candidate;
        this.resumeId = resumeId;
    }

    /** @return the history entry for the initial stage */
    public StageHistory initialHistory(CurrentUser actor) {
        return new StageHistory(this, null, stage, actor.id(), null, appliedAt);
    }

    /**
     * Moves the application along the pipeline.
     *
     * @return the history entry describing the move
     */
    public StageHistory moveTo(ApplicationStage target, CurrentUser actor, String reason) {
        if (!stage.canMoveTo(target)) {
            throw ApiException.businessRule("invalid-stage-transition", "Invalid stage transition",
                    "Cannot move application from " + stage + " to " + target + ".");
        }
        if (target.isHiringDecision() && !canDecide(actor)) {
            throw new AccessDeniedException("Only the job's hiring manager or an admin can move to " + target);
        }
        String cleanReason = reason == null || reason.isBlank() ? null : reason.strip();
        if (target == ApplicationStage.REJECTED) {
            if (cleanReason == null) {
                throw ApiException.businessRule("rejection-reason-required", "Rejection reason required",
                        "Give a reason when rejecting an application.");
            }
            rejectionReason = cleanReason;
        }
        ApplicationStage from = stage;
        stage = target;
        return new StageHistory(this, from, target, actor.id(), cleanReason, Instant.now());
    }

    // Ownership is checked here too: someone who is also a recruiter can see jobs they do not manage.
    private boolean canDecide(CurrentUser actor) {
        return actor.hasAnyRole(Roles.ADMIN)
                || actor.hasAnyRole(Roles.HIRING_MANAGER) && actor.id().equals(job.getHiringManagerId());
    }

    public Job getJob() {
        return job;
    }

    public Candidate getCandidate() {
        return candidate;
    }

    public UUID getResumeId() {
        return resumeId;
    }

    public ApplicationStage getStage() {
        return stage;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public Instant getAppliedAt() {
        return appliedAt;
    }

    public long getVersion() {
        return version == null ? 0 : version;
    }
}
