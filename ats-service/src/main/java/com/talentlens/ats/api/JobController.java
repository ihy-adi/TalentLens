package com.talentlens.ats.api;

import java.net.URI;
import java.util.UUID;

import com.talentlens.ats.application.JobService;
import com.talentlens.ats.application.model.JobModels.JobRequest;
import com.talentlens.ats.application.model.JobModels.JobResponse;
import com.talentlens.ats.application.model.JobModels.JobSummary;
import com.talentlens.ats.application.model.JobModels.PipelineResponse;
import com.talentlens.ats.domain.JobStatus;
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
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Jobs")
@RestController
@RequestMapping("/api/v1/jobs")
public class JobController {

    private final JobService jobs;

    public JobController(JobService jobs) {
        this.jobs = jobs;
    }

    @Operation(summary = "Create a draft job")
    @PostMapping
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public ResponseEntity<JobResponse> create(@Valid @RequestBody JobRequest request) {
        JobResponse job = jobs.create(request);
        return ResponseEntity.created(URI.create("/api/v1/jobs/" + job.id())).eTag(ETags.of(job.version())).body(job);
    }

    @Operation(summary = "List jobs", description = "Hiring managers see only the jobs assigned to them.")
    @GetMapping
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'INTERVIEWER', 'ADMIN')")
    public PagedModel<JobSummary> list(
            @RequestParam(required = false) JobStatus status,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) UUID hiringManagerId,
            @RequestParam(required = false) String q,
            @ParameterObject @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable) {
        return new PagedModel<>(jobs.list(status, department, hiringManagerId, q,
                Paging.checked(pageable, "createdAt", "publishedAt", "title", "department", "status")));
    }

    @Operation(summary = "Get a job with its skills")
    @GetMapping("/{jobId}")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'INTERVIEWER', 'ADMIN')")
    public ResponseEntity<JobResponse> get(@PathVariable UUID jobId) {
        return ok(jobs.get(jobId));
    }

    @Operation(summary = "Replace a job's details and skills",
            description = "Send If-Match with the last ETag to be told (412) about concurrent edits.")
    @PutMapping("/{jobId}")
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public ResponseEntity<JobResponse> update(@PathVariable UUID jobId, @Valid @RequestBody JobRequest request,
                                              @RequestHeader(name = HttpHeaders.IF_MATCH, required = false)
                                              String ifMatch) {
        return ok(jobs.update(jobId, request, ifMatch));
    }

    @Operation(summary = "Publish a draft job", description = "DRAFT to OPEN; the job starts accepting applications.")
    @PostMapping("/{jobId}/publish")
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public ResponseEntity<JobResponse> publish(@PathVariable UUID jobId,
                                               @RequestHeader(name = HttpHeaders.IF_MATCH, required = false)
                                               String ifMatch) {
        return ok(jobs.publish(jobId, ifMatch));
    }

    @Operation(summary = "Close an open job")
    @PostMapping("/{jobId}/close")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public ResponseEntity<JobResponse> close(@PathVariable UUID jobId,
                                             @RequestHeader(name = HttpHeaders.IF_MATCH, required = false)
                                             String ifMatch) {
        return ok(jobs.close(jobId, ifMatch));
    }

    @Operation(summary = "Count a job's applications per stage")
    @GetMapping("/{jobId}/pipeline")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')")
    public PipelineResponse pipeline(@PathVariable UUID jobId) {
        return jobs.pipeline(jobId);
    }

    private static ResponseEntity<JobResponse> ok(JobResponse job) {
        return ResponseEntity.ok().eTag(ETags.of(job.version())).body(job);
    }
}
