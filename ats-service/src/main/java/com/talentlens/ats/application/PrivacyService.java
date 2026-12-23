package com.talentlens.ats.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

import com.talentlens.ats.application.model.PrivacyModels.OwnApplication;
import com.talentlens.ats.application.model.PrivacyModels.OwnData;
import com.talentlens.ats.application.model.PrivacyModels.PrivacyLink;
import com.talentlens.ats.domain.Candidate;
import com.talentlens.ats.infrastructure.ApplicationRepository;
import com.talentlens.ats.infrastructure.CandidateRepository;
import com.talentlens.common.error.ApiException;
import com.talentlens.common.error.ProblemTypes;
import com.talentlens.common.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * "Show me my data" and "delete my data" for candidates, who have no account. An admin creates a
 * link for them; whoever holds its token acts as the candidate until it expires.
 */
@Service
@Transactional
public class PrivacyService {

    static final Duration VALIDITY = Duration.ofDays(7);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final CandidateRepository candidates;
    private final ApplicationRepository applications;
    private final CandidateService candidateService;
    private final JdbcClient jdbc;

    public PrivacyService(CandidateRepository candidates, ApplicationRepository applications,
                          CandidateService candidateService, JdbcClient jdbc) {
        this.candidates = candidates;
        this.applications = applications;
        this.candidateService = candidateService;
        this.jdbc = jdbc;
    }

    public PrivacyLink createLink(UUID candidateId) {
        if (!candidates.existsById(candidateId)) {
            throw ApiException.notFound("Candidate", candidateId);
        }
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        Instant expiresAt = Instant.now().plus(VALIDITY).truncatedTo(ChronoUnit.SECONDS);
        jdbc.sql("""
                        INSERT INTO privacy_link (candidate_id, token_hash, created_by, expires_at)
                        VALUES (:candidateId, :hash, :createdBy, :expiresAt)
                        ON CONFLICT (candidate_id) DO UPDATE SET token_hash = excluded.token_hash,
                            created_by = excluded.created_by, expires_at = excluded.expires_at
                        """)
                .param("candidateId", candidateId).param("hash", hash(token))
                .param("createdBy", CurrentUser.get().id())
                .param("expiresAt", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC)).update();
        return new PrivacyLink(token, expiresAt);
    }

    /** Leaves out what others wrote about the candidate, such as notes and reasons. */
    @Transactional(readOnly = true)
    public OwnData show(String token) {
        Candidate candidate = candidates.findById(candidateOf(token)).orElseThrow(PrivacyService::invalidLink);
        return new OwnData(candidate.getFirstName(), candidate.getLastName(), candidate.getEmail(),
                candidate.getPhone(), candidate.getLocation(), candidate.getLinkedinUrl(), candidate.isConsentGiven(),
                candidate.getLatestResumeId() != null, candidate.getCreatedAt(),
                applications.findByCandidateIdOrderByAppliedAtDesc(candidate.getId()).stream()
                        .map(a -> new OwnApplication(a.getJob().getTitle(), a.getAppliedAt())).toList());
    }

    public void erase(String token) {
        candidateService.delete(candidateOf(token));
    }

    private UUID candidateOf(String token) {
        return jdbc.sql("SELECT candidate_id FROM privacy_link WHERE token_hash = :hash AND expires_at > now()")
                .param("hash", hash(token)).query(UUID.class).optional().orElseThrow(PrivacyService::invalidLink);
    }

    private static ApiException invalidLink() {
        return new ApiException(HttpStatus.NOT_FOUND, ProblemTypes.of("invalid-privacy-link"), "Invalid privacy link",
                "The link is wrong, expired or already used.");
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
