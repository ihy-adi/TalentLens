package com.talentlens.ats.application;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.talentlens.ats.application.model.ApplicationModels.ApplicationResponse;
import com.talentlens.ats.application.model.CandidateModels.CandidatePatch;
import com.talentlens.ats.application.model.CandidateModels.CandidateRequest;
import com.talentlens.ats.application.model.CandidateModels.CandidateResponse;
import com.talentlens.ats.application.model.CandidateModels.CandidateSummary;
import com.talentlens.ats.domain.AtsEvents.CandidateCreated;
import com.talentlens.ats.domain.AtsEvents.CandidateDeleted;
import com.talentlens.ats.domain.Candidate;
import com.talentlens.ats.domain.CandidateSource;
import com.talentlens.ats.infrastructure.ApplicationRepository;
import com.talentlens.ats.infrastructure.CandidateRepository;
import com.talentlens.ats.infrastructure.Specs;
import com.talentlens.common.error.ApiException;
import com.talentlens.common.error.ProblemTypes;
import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.common.security.CurrentUser;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class CandidateService {

    private final CandidateRepository candidates;
    private final ApplicationRepository applications;
    private final OutboxPublisher outbox;

    public CandidateService(CandidateRepository candidates, ApplicationRepository applications,
                            OutboxPublisher outbox) {
        this.candidates = candidates;
        this.applications = applications;
        this.outbox = outbox;
    }

    public CandidateResponse create(CandidateRequest request) {
        requireEmailAvailable(request.email(), null);
        Candidate candidate = new Candidate(request.firstName(), request.lastName(), request.email(),
                request.source(), request.consentGiven());
        candidate.updateContact(request.phone(), request.location(), request.linkedinUrl());
        candidates.saveAndFlush(candidate);
        outbox.publish(new CandidateCreated(candidate.getId()));
        return CandidateResponse.of(candidate, List.of());
    }

    @Transactional(readOnly = true)
    public Page<CandidateSummary> search(String text, CandidateSource source, Pageable pageable) {
        return candidates.findAll(
                        Specification.allOf(List.of(Specs.candidateText(text), Specs.equal("source", source))),
                        pageable)
                .map(CandidateSummary::of);
    }

    @Transactional(readOnly = true)
    public CandidateResponse get(UUID candidateId) {
        UUID managerFilter = AccessPolicy.applicationManagerFilter(CurrentUser.get());
        Candidate candidate = find(candidateId);
        List<ApplicationResponse> visible = applications.findByCandidateIdOrderByAppliedAtDesc(candidateId).stream()
                .filter(a -> managerFilter == null || managerFilter.equals(a.getJob().getHiringManagerId()))
                .map(ApplicationResponse::of)
                .toList();
        if (managerFilter != null && visible.isEmpty()) {
            throw ApiException.notFound("Candidate", candidateId);
        }
        CandidateResponse response = CandidateResponse.of(candidate, visible);
        return managerFilter == null ? response : response.withoutActivity();
    }

    public CandidateResponse update(UUID candidateId, CandidatePatch patch) {
        Candidate candidate = find(candidateId);
        if (patch.email() != null) {
            requireEmailAvailable(patch.email(), candidateId);
            candidate.changeEmail(patch.email());
        }
        candidate.rename(patch.firstName(), patch.lastName());
        candidate.updateContact(patch.phone(), patch.location(), patch.linkedinUrl());
        if (patch.source() != null) {
            candidate.changeSource(patch.source());
        }
        if (patch.consentGiven() != null) {
            candidate.changeConsent(patch.consentGiven());
        }
        candidate.recordActivity();
        candidates.flush();
        return CandidateResponse.of(candidate,
                applications.findByCandidateIdOrderByAppliedAtDesc(candidateId).stream()
                        .map(ApplicationResponse::of).toList());
    }

    /** Erases the candidate here (applications, history and notes cascade) and tells other services to do the same. */
    public void delete(UUID candidateId) {
        candidates.delete(find(candidateId));
        candidates.flush();
        outbox.publish(new CandidateDeleted(candidateId));
    }

    private Candidate find(UUID candidateId) {
        return candidates.findById(candidateId)
                .orElseThrow(() -> ApiException.notFound("Candidate", candidateId));
    }

    private void requireEmailAvailable(String email, UUID ownId) {
        candidates.findByEmail(Candidate.normalizeEmail(email))
                .filter(existing -> !existing.getId().equals(ownId))
                .ifPresent(existing -> {
                    throw new ApiException(HttpStatus.CONFLICT, ProblemTypes.of("duplicate-candidate"),
                            "Candidate already exists", "A candidate with this email already exists.",
                            Map.of("existingCandidateId", existing.getId(),
                                    "existingCandidate", "/api/v1/candidates/" + existing.getId()));
                });
    }
}
