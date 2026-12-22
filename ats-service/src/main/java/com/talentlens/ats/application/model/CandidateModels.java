package com.talentlens.ats.application.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.talentlens.ats.application.model.ApplicationModels.ApplicationResponse;
import com.talentlens.ats.domain.Candidate;
import com.talentlens.ats.domain.CandidateSource;
import com.talentlens.ats.domain.ResumeStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request and response bodies of the candidate endpoints. */
public final class CandidateModels {

    // Blank is allowed so a PATCH can clear the field.
    private static final String HTTP_URL_OR_BLANK = "\\s*|https?://\\S+";
    private static final String NOT_BLANK = "(?s).*\\S.*";

    private CandidateModels() {
    }

    public record CandidateRequest(
            @Schema(example = "Asha") @NotBlank @Size(max = 100) String firstName,
            @Schema(example = "Rao") @NotBlank @Size(max = 100) String lastName,
            @Schema(example = "asha.rao@example.com") @NotBlank @Email @Size(max = 320) String email,
            @Schema(example = "+91 98765 43210") @Size(max = 40) String phone,
            @Schema(example = "Pune") @Size(max = 200) String location,
            @Schema(example = "https://www.linkedin.com/in/example")
            @Size(max = 500) @Pattern(regexp = HTTP_URL_OR_BLANK, message = "must be an http(s) URL")
            String linkedinUrl,
            @NotNull CandidateSource source,
            @Schema(description = "Candidate agreed to their data being processed") @NotNull Boolean consentGiven) {
    }

    @Schema(description = "Omitted or null fields are unchanged; a blank phone, location or linkedinUrl clears it")
    public record CandidatePatch(
            @Size(max = 100) @Pattern(regexp = NOT_BLANK, message = "must not be blank") String firstName,
            @Size(max = 100) @Pattern(regexp = NOT_BLANK, message = "must not be blank") String lastName,
            @Email @Size(max = 320) @Pattern(regexp = NOT_BLANK, message = "must not be blank") String email,
            @Size(max = 40) String phone,
            @Size(max = 200) String location,
            @Size(max = 500) @Pattern(regexp = HTTP_URL_OR_BLANK, message = "must be an http(s) URL")
            String linkedinUrl,
            CandidateSource source,
            Boolean consentGiven) {
    }

    public record CandidateSummary(UUID id, String firstName, String lastName, String email, String location,
                                   CandidateSource source, ResumeStatus resumeStatus, Instant lastActivityAt) {

        public static CandidateSummary of(Candidate c) {
            return new CandidateSummary(c.getId(), c.getFirstName(), c.getLastName(), c.getEmail(), c.getLocation(),
                    c.getSource(), c.getResumeStatus(), c.getLastActivityAt());
        }
    }

    public record CandidateResponse(UUID id, String firstName, String lastName, String email, String phone,
                                    String location, String linkedinUrl, CandidateSource source,
                                    UUID latestResumeId, ResumeStatus resumeStatus, boolean consentGiven,
                                    Instant lastActivityAt, Instant createdAt, Instant updatedAt,
                                    List<ApplicationResponse> applications) {

        /** Hides activity times, which would reveal that the candidate is active on another manager's job. */
        public CandidateResponse withoutActivity() {
            return new CandidateResponse(id, firstName, lastName, email, phone, location, linkedinUrl, source,
                    latestResumeId, resumeStatus, consentGiven, null, createdAt, null, applications);
        }

        public static CandidateResponse of(Candidate c, List<ApplicationResponse> applications) {
            return new CandidateResponse(c.getId(), c.getFirstName(), c.getLastName(), c.getEmail(), c.getPhone(),
                    c.getLocation(), c.getLinkedinUrl(), c.getSource(), c.getLatestResumeId(), c.getResumeStatus(),
                    c.isConsentGiven(), c.getLastActivityAt(), c.getCreatedAt(), c.getUpdatedAt(), applications);
        }
    }
}
