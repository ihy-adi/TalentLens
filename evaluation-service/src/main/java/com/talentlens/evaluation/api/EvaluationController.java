package com.talentlens.evaluation.api;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.talentlens.common.web.ETags;
import com.talentlens.evaluation.application.EvaluationModels.InterviewChange;
import com.talentlens.evaluation.application.EvaluationModels.InterviewList;
import com.talentlens.evaluation.application.EvaluationModels.InterviewRequest;
import com.talentlens.evaluation.application.EvaluationModels.InterviewResponse;
import com.talentlens.evaluation.application.EvaluationModels.ScorecardRequest;
import com.talentlens.evaluation.application.EvaluationModels.ScorecardResponse;
import com.talentlens.evaluation.application.EvaluationModels.SummaryResponse;
import com.talentlens.evaluation.application.EvaluationModels.TemplateRequest;
import com.talentlens.evaluation.application.EvaluationModels.TemplateResponse;
import com.talentlens.evaluation.application.InterviewService;
import com.talentlens.evaluation.application.ScorecardService;
import com.talentlens.evaluation.application.TemplateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Evaluation", description = "Structured interview feedback. Interviewers write independently: they see "
        + "other scorecards only after submitting their own.")
@RestController
@RequestMapping("/api/v1/evaluation")
public class EvaluationController {

    private static final String ANY_ROLE = "hasAnyRole('INTERVIEWER', 'RECRUITER', 'HIRING_MANAGER', 'ADMIN')";
    private static final String OVERSEER = "hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'ADMIN')";

    private final TemplateService templates;
    private final InterviewService interviews;
    private final ScorecardService scorecards;

    public EvaluationController(TemplateService templates, InterviewService interviews, ScorecardService scorecards) {
        this.templates = templates;
        this.interviews = interviews;
        this.scorecards = scorecards;
    }

    @Operation(summary = "Create or replace a job's scorecard template",
            description = "Weights must add up to 1. Interviews that already exist keep the version they started with.")
    @PostMapping("/jobs/{jobId}/scorecard-template")
    @PreAuthorize(OVERSEER)
    public ResponseEntity<TemplateResponse> saveTemplate(@PathVariable UUID jobId,
                                                         @Valid @RequestBody TemplateRequest request) {
        return ResponseEntity.created(URI.create("/api/v1/evaluation/jobs/" + jobId + "/scorecard-template"))
                .body(templates.save(jobId, request));
    }

    @Operation(summary = "Get a job's current scorecard template")
    @GetMapping("/jobs/{jobId}/scorecard-template")
    @PreAuthorize(ANY_ROLE)
    public TemplateResponse template(@PathVariable UUID jobId) {
        return templates.get(jobId);
    }

    @Operation(summary = "Schedule an interview", description = "Also creates the interviewer's empty scorecard.")
    @PostMapping("/interviews")
    @PreAuthorize(OVERSEER)
    public ResponseEntity<InterviewResponse> schedule(@Valid @RequestBody InterviewRequest request) {
        InterviewResponse interview = interviews.schedule(request);
        return ResponseEntity.created(URI.create("/api/v1/evaluation/interviews/" + interview.id()))
                .body(interview);
    }

    @Operation(summary = "List interviews, latest first",
            description = "Interviewers see their own, hiring managers those on their jobs, others all.")
    @GetMapping("/interviews")
    @PreAuthorize(ANY_ROLE)
    public InterviewList interviews(@RequestParam(required = false) UUID applicationId,
                                    @RequestParam(defaultValue = "false") boolean mine,
                                    @RequestParam(defaultValue = "0") @Min(0) int page,
                                    @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return interviews.list(applicationId, mine, page, size);
    }

    @Operation(summary = "Get an interview")
    @GetMapping("/interviews/{interviewId}")
    @PreAuthorize(ANY_ROLE)
    public InterviewResponse interview(@PathVariable UUID interviewId) {
        return interviews.get(interviewId);
    }

    @Operation(summary = "Reschedule or cancel an interview",
            description = "Possible until the scorecard is submitted. A cancelled interview takes no feedback.")
    @PatchMapping("/interviews/{interviewId}")
    @PreAuthorize(OVERSEER)
    public InterviewResponse change(@PathVariable UUID interviewId, @Valid @RequestBody InterviewChange change) {
        return interviews.change(interviewId, change);
    }

    @Operation(summary = "Get a scorecard", description = "Drafts are visible only to their interviewer.")
    @GetMapping("/scorecards/{scorecardId}")
    @PreAuthorize(ANY_ROLE)
    public ResponseEntity<ScorecardResponse> scorecard(@PathVariable UUID scorecardId) {
        return ok(scorecards.get(scorecardId));
    }

    @Operation(summary = "Save your draft", description = "Replaces the whole draft, which may be incomplete.")
    @PutMapping("/scorecards/{scorecardId}")
    @PreAuthorize(ANY_ROLE)
    public ResponseEntity<ScorecardResponse> saveDraft(@PathVariable UUID scorecardId,
                                                       @Valid @RequestBody ScorecardRequest request,
                                                       @RequestHeader(name = HttpHeaders.IF_MATCH, required = false)
                                                       String ifMatch) {
        return ok(scorecards.saveDraft(scorecardId, request, ifMatch));
    }

    @Operation(summary = "Submit your scorecard",
            description = "Needs a rating with evidence for every competency and a recommendation. Cannot be undone.")
    @PostMapping("/scorecards/{scorecardId}/submit")
    @PreAuthorize(ANY_ROLE)
    public ResponseEntity<ScorecardResponse> submit(@PathVariable UUID scorecardId,
                                                    @RequestHeader(name = HttpHeaders.IF_MATCH, required = false)
                                                    String ifMatch) {
        return ok(scorecards.submit(scorecardId, ifMatch));
    }

    @Operation(summary = "List an application's submitted scorecards",
            description = "Interviewers get 403 until they have submitted all of their own for this application.")
    @GetMapping("/applications/{applicationId}/scorecards")
    @PreAuthorize(ANY_ROLE)
    public List<ScorecardResponse> submitted(@PathVariable UUID applicationId) {
        return scorecards.submitted(applicationId);
    }

    @Operation(summary = "Summarize an application's submitted scorecards")
    @GetMapping("/applications/{applicationId}/summary")
    @PreAuthorize(OVERSEER)
    public SummaryResponse summary(@PathVariable UUID applicationId) {
        return scorecards.summary(applicationId);
    }

    private static ResponseEntity<ScorecardResponse> ok(ScorecardResponse scorecard) {
        return ResponseEntity.ok().eTag(ETags.of(scorecard.version())).body(scorecard);
    }
}
