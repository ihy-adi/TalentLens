package com.talentlens.resume.api;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.talentlens.resume.application.ResumeModels.DownloadResponse;
import com.talentlens.resume.application.ResumeModels.ParsedResumeResponse;
import com.talentlens.resume.application.ResumeModels.ResumeResponse;
import com.talentlens.resume.application.ResumeModels.UploadResult;
import com.talentlens.resume.application.ResumeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "Resumes", description = "Hiring managers see only resumes of candidates who applied to their jobs, "
        + "interviewers only of candidates they interview.")
@RestController
@RequestMapping("/api/v1")
public class ResumeController {

    private final ResumeService resumes;

    public ResumeController(ResumeService resumes) {
        this.resumes = resumes;
    }

    @Operation(summary = "Upload a resume (PDF or DOCX, up to 5 MB)",
            description = "Parsing runs in the background: poll the resume until its status is PARSED or FAILED. "
                    + "Uploading the same file again for a candidate returns the existing resume with 200.")
    @PostMapping(path = "/resumes", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public ResponseEntity<ResumeResponse> upload(@RequestParam UUID candidateId, @RequestPart MultipartFile file)
            throws IOException {
        UploadResult result = resumes.upload(candidateId, file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.status(result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .location(URI.create("/api/v1/resumes/" + result.resume().id()))
                .body(result.resume());
    }

    @Operation(summary = "Get a resume's metadata and parsing status")
    @GetMapping("/resumes/{resumeId}")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'INTERVIEWER', 'ADMIN')")
    public ResumeResponse get(@PathVariable UUID resumeId) {
        return resumes.get(resumeId);
    }

    @Operation(summary = "Get the structured profile", description = "Answers 409 until the resume is parsed.")
    @GetMapping("/resumes/{resumeId}/parsed")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'INTERVIEWER', 'ADMIN')")
    public ParsedResumeResponse parsed(@PathVariable UUID resumeId) {
        return resumes.parsed(resumeId);
    }

    @Operation(summary = "Get a download link that works for 5 minutes")
    @GetMapping("/resumes/{resumeId}/download")
    @PreAuthorize("hasAnyRole('RECRUITER', 'HIRING_MANAGER', 'INTERVIEWER', 'ADMIN')")
    public DownloadResponse download(@PathVariable UUID resumeId) {
        return resumes.download(resumeId);
    }

    @Operation(summary = "Parse a resume again, for example after a parser upgrade")
    @PostMapping("/resumes/{resumeId}/reparse")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize("hasRole('ADMIN')")
    public ResumeResponse reparse(@PathVariable UUID resumeId) {
        return resumes.reparse(resumeId);
    }

    @Operation(summary = "List a candidate's resumes, newest first")
    @GetMapping("/candidates/{candidateId}/resumes")
    @PreAuthorize("hasAnyRole('RECRUITER', 'ADMIN')")
    public List<ResumeResponse> byCandidate(@PathVariable UUID candidateId) {
        return resumes.byCandidate(candidateId);
    }
}
