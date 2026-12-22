package com.talentlens.ats.api;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.talentlens.ats.application.ApplicationService;
import com.talentlens.ats.application.model.ApplicationModels.ApplicationRequest;
import com.talentlens.ats.application.model.ApplicationModels.ApplicationResponse;
import com.talentlens.ats.application.model.ApplicationModels.NoteRequest;
import com.talentlens.ats.application.model.ApplicationModels.NoteResponse;
import com.talentlens.ats.application.model.ApplicationModels.StageChangeRequest;
import com.talentlens.ats.application.model.ApplicationModels.StageHistoryResponse;
import com.talentlens.ats.domain.ApplicationStage;
import com.talentlens.common.web.ETags;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Applications", description = "Hiring managers work only with applications to their own jobs.")
@RestController
@RequestMapping("/api/v1/applications")
public class ApplicationController {

    private final ApplicationService applications;

    public ApplicationController(ApplicationService applications) {
        this.applications = applications;
    }

    @Operation(summary = "Apply a candidate to an open job")
    @PostMapping
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public ResponseEntity<ApplicationResponse> submit(@Valid @RequestBody ApplicationRequest request) {
        ApplicationResponse application = applications.submit(request);
        return ResponseEntity.created(URI.create("/api/v1/applications/" + application.id()))
                .eTag(ETags.of(application.version())).body(application);
    }

    @Operation(summary = "List applications")
    @GetMapping
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public PagedModel<ApplicationResponse> list(
            @RequestParam(required = false) UUID jobId,
            @RequestParam(required = false) ApplicationStage stage,
            @RequestParam(required = false) UUID candidateId,
            @ParameterObject @PageableDefault(size = 20, sort = "appliedAt", direction = Sort.Direction.DESC)
            Pageable pageable) {
        return new PagedModel<>(applications.list(jobId, stage, candidateId,
                Paging.checked(pageable, "appliedAt", "updatedAt", "stage")));
    }

    @Operation(summary = "Get an application")
    @GetMapping("/{applicationId}")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public ResponseEntity<ApplicationResponse> get(@PathVariable UUID applicationId) {
        return ok(applications.get(applicationId));
    }

    @Operation(summary = "Move an application to another stage",
            description = "Rejecting needs a reason. Only the job's hiring manager or an admin can move to OFFER or HIRED.")
    @PostMapping("/{applicationId}/stage")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public ResponseEntity<ApplicationResponse> changeStage(@PathVariable UUID applicationId,
                                                           @Valid @RequestBody StageChangeRequest request,
                                                           @RequestHeader(name = HttpHeaders.IF_MATCH,
                                                                   required = false) String ifMatch) {
        return ok(applications.moveTo(applicationId, request.toStage(), request.reason(), ifMatch));
    }

    @Operation(summary = "Get the stage history, oldest first")
    @GetMapping("/{applicationId}/history")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public List<StageHistoryResponse> history(@PathVariable UUID applicationId) {
        return applications.history(applicationId);
    }

    @Operation(summary = "Add a note")
    @PostMapping("/{applicationId}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public NoteResponse addNote(@PathVariable UUID applicationId, @Valid @RequestBody NoteRequest request) {
        return applications.addNote(applicationId, request.body());
    }

    @Operation(summary = "List notes, oldest first")
    @GetMapping("/{applicationId}/notes")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public List<NoteResponse> notes(@PathVariable UUID applicationId) {
        return applications.notes(applicationId);
    }

    private static ResponseEntity<ApplicationResponse> ok(ApplicationResponse application) {
        return ResponseEntity.ok().eTag(ETags.of(application.version())).body(application);
    }
}
