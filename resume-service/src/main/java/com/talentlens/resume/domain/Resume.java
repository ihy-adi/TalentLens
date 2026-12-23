package com.talentlens.resume.domain;

import java.time.Instant;
import java.util.UUID;

/** An uploaded file and where it is in the parsing process. */
public record Resume(
        UUID id,
        UUID candidateId,
        String storageKey,
        String originalFilename,
        String contentType,
        long sizeBytes,
        ResumeStatus status,
        int parseAttempts,
        String errorMessage,
        UUID uploadedBy,
        Instant uploadedAt,
        Instant parsedAt,
        String traceId) {
}
