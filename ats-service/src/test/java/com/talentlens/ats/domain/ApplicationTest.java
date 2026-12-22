package com.talentlens.ats.domain;

import static com.talentlens.ats.domain.ApplicationStage.APPLIED;
import static com.talentlens.ats.domain.ApplicationStage.HIRED;
import static com.talentlens.ats.domain.ApplicationStage.INTERVIEW;
import static com.talentlens.ats.domain.ApplicationStage.OFFER;
import static com.talentlens.ats.domain.ApplicationStage.REJECTED;
import static com.talentlens.ats.domain.ApplicationStage.SCREENING;
import static com.talentlens.ats.domain.ApplicationStage.WITHDRAWN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.talentlens.common.error.ApiException;
import com.talentlens.common.security.CurrentUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.security.access.AccessDeniedException;

class ApplicationTest {

    private static final CurrentUser RECRUITER = user("RECRUITER");
    private static final CurrentUser MANAGER = user("HIRING_MANAGER");

    // Spelled out from the state diagram in assets/03-data-model.md, independently of the enum's own table.
    private static final Map<ApplicationStage, Set<ApplicationStage>> ALLOWED = Map.of(
            APPLIED, Set.of(SCREENING, REJECTED, WITHDRAWN),
            SCREENING, Set.of(INTERVIEW, REJECTED, WITHDRAWN),
            INTERVIEW, Set.of(OFFER, REJECTED, WITHDRAWN),
            OFFER, Set.of(HIRED, REJECTED, WITHDRAWN),
            HIRED, Set.of(), REJECTED, Set.of(), WITHDRAWN, Set.of());

    @ParameterizedTest
    @EnumSource
    void allowsExactlyTheDocumentedMoves(ApplicationStage from) {
        for (ApplicationStage to : ApplicationStage.values()) {
            Application application = applicationAt(from);
            if (ALLOWED.get(from).contains(to)) {
                StageHistory entry = application.moveTo(to, MANAGER, "because");
                assertThat(application.getStage()).isEqualTo(to);
                assertThat(entry.getFromStage()).isEqualTo(from);
                assertThat(entry.getToStage()).isEqualTo(to);
                assertThat(entry.getChangedBy()).isEqualTo(MANAGER.id());
            } else {
                assertProblem(() -> application.moveTo(to, MANAGER, "because"), "invalid-stage-transition");
                assertThat(application.getStage()).isEqualTo(from);
            }
        }
    }

    @Test
    void recruitersCannotMakeHiringDecisions() {
        Application interviewing = applicationAt(INTERVIEW);
        Application offered = applicationAt(OFFER);

        assertThatThrownBy(() -> interviewing.moveTo(OFFER, RECRUITER, null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> offered.moveTo(HIRED, RECRUITER, null)).isInstanceOf(AccessDeniedException.class);
        assertThat(interviewing.getStage()).isEqualTo(INTERVIEW);
    }

    @Test
    void anotherJobsManagerCannotDecideEvenWhenAlsoARecruiter() {
        CurrentUser both = new CurrentUser(UUID.randomUUID(), null, "Both", Set.of("RECRUITER", "HIRING_MANAGER"));

        assertThatThrownBy(() -> applicationAt(INTERVIEW).moveTo(OFFER, both, null))
                .isInstanceOf(AccessDeniedException.class);
        applicationAt(INTERVIEW).moveTo(OFFER, user("ADMIN"), null);
    }

    @Test
    void rejectingNeedsAReason() {
        Application application = applicationAt(APPLIED);

        assertProblem(() -> application.moveTo(REJECTED, RECRUITER, "  "), "rejection-reason-required");
        assertThat(application.getStage()).isEqualTo(APPLIED);

        application.moveTo(REJECTED, RECRUITER, " Not enough Kafka ");
        assertThat(application.getRejectionReason()).isEqualTo("Not enough Kafka");
    }

    @Test
    void onlyOpenJobsAcceptApplications() {
        Job draft = JobTest.job();
        assertProblem(() -> new Application(draft, candidate(), null), "job-not-open");

        draft.publish();
        draft.close();
        assertProblem(() -> new Application(draft, candidate(), null), "job-not-open");
    }

    static void assertProblem(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String slug) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class,
                ex -> assertThat(ex.getType().toString()).endsWith("/" + slug));
    }

    private static Application applicationAt(ApplicationStage stage) {
        Job job = JobTest.jobManagedBy(MANAGER.id());
        job.publish();
        Application application = new Application(job, candidate(), null);
        List<ApplicationStage> path = switch (stage) {
            case APPLIED -> List.of();
            case REJECTED -> List.of(REJECTED);
            case WITHDRAWN -> List.of(WITHDRAWN);
            default -> List.of(SCREENING, INTERVIEW, OFFER, HIRED).subList(0, stage.ordinal());
        };
        path.forEach(step -> application.moveTo(step, MANAGER, "setup"));
        return application;
    }

    private static Candidate candidate() {
        return new Candidate("Asha", "Rao", "asha@example.com", CandidateSource.REFERRAL, true);
    }

    private static CurrentUser user(String role) {
        return new CurrentUser(UUID.randomUUID(), role + "@example.com", role, Set.of(role));
    }
}
