package com.talentlens.ats.application.model;

import java.time.Instant;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request and response bodies of the privacy endpoints. */
public final class PrivacyModels {

    private PrivacyModels() {
    }

    @Schema(description = "Shown only once. Send the token to the candidate; it gives access to their data")
    public record PrivacyLink(String token, Instant expiresAt) {
    }

    /** In the body rather than the URL, because URLs end up in logs. */
    public record TokenRequest(@NotBlank @Size(max = 100) String token) {
    }

    public record OwnData(String firstName, String lastName, String email, String phone, String location,
                          String linkedinUrl, boolean consentGiven, boolean resumeStored, Instant storedSince,
                          List<OwnApplication> applications) {
    }

    public record OwnApplication(String jobTitle, Instant appliedAt) {
    }
}
