package com.talentlens.ats.api;

import java.net.URI;
import java.util.UUID;

import com.talentlens.ats.application.CandidateService;
import com.talentlens.ats.application.model.CandidateModels.CandidatePatch;
import com.talentlens.ats.application.model.CandidateModels.CandidateRequest;
import com.talentlens.ats.application.model.CandidateModels.CandidateResponse;
import com.talentlens.ats.application.model.CandidateModels.CandidateSummary;
import com.talentlens.ats.domain.CandidateSource;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Candidates")
@RestController
@RequestMapping("/api/v1/candidates")
public class CandidateController {

    private final CandidateService candidates;

    public CandidateController(CandidateService candidates) {
        this.candidates = candidates;
    }

    @Operation(summary = "Add a candidate",
            description = "Answers 409 with a link to the existing candidate when the email is already known.")
    @PostMapping
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public ResponseEntity<CandidateResponse> create(@Valid @RequestBody CandidateRequest request) {
        CandidateResponse candidate = candidates.create(request);
        return ResponseEntity.created(URI.create("/api/v1/candidates/" + candidate.id())).body(candidate);
    }

    @Operation(summary = "Search candidates by name or email")
    @GetMapping
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public PagedModel<CandidateSummary> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) CandidateSource source,
            @ParameterObject @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable) {
        return new PagedModel<>(candidates.search(q, source,
                Paging.checked(pageable, "createdAt", "lastActivityAt", "firstName", "lastName", "email")));
    }

    @Operation(summary = "Get a candidate with their applications",
            description = "Hiring managers see only candidates who applied to their jobs.")
    @GetMapping("/{candidateId}")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public CandidateResponse get(@PathVariable UUID candidateId) {
        return candidates.get(candidateId);
    }

    @Operation(summary = "Update contact details",
            description = "Changes only the given fields; when two people edit the same field, the last one wins.")
    @PatchMapping("/{candidateId}")
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public CandidateResponse update(@PathVariable UUID candidateId, @Valid @RequestBody CandidatePatch patch) {
        return candidates.update(candidateId, patch);
    }

    @Operation(summary = "Erase a candidate and all their data")
    @DeleteMapping("/{candidateId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> delete(@PathVariable UUID candidateId) {
        candidates.delete(candidateId);
        return ResponseEntity.noContent().build();
    }
}
