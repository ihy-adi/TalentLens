package com.talentlens.ats.domain;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A person who can apply to jobs. There is no version column: pipeline activity updates
 * {@code lastActivityAt} while recruiters edit contact details, and {@link DynamicUpdate} keeps
 * those writes to separate columns.
 */
@Entity
@Table(name = "candidate")
@DynamicUpdate
public class Candidate extends AuditedEntity {

    @Column(nullable = false)
    private String firstName;

    @Column(nullable = false)
    private String lastName;

    @Column(nullable = false)
    private String email;

    private String phone;

    private String location;

    private String linkedinUrl;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private CandidateSource source;

    private UUID latestResumeId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private ResumeStatus resumeStatus;

    @Column(nullable = false)
    private boolean consentGiven;

    @Column(nullable = false)
    private Instant lastActivityAt;

    protected Candidate() {
    }

    public Candidate(String firstName, String lastName, String email, CandidateSource source, boolean consentGiven) {
        this.firstName = firstName.strip();
        this.lastName = lastName.strip();
        this.email = normalizeEmail(email);
        this.source = source;
        this.consentGiven = consentGiven;
        recordActivity();
    }

    public static String normalizeEmail(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    public void rename(String firstName, String lastName) {
        if (firstName != null) {
            this.firstName = firstName.strip();
        }
        if (lastName != null) {
            this.lastName = lastName.strip();
        }
    }

    public void changeEmail(String email) {
        this.email = normalizeEmail(email);
    }

    /** For each field, {@code null} keeps the current value and a blank string clears it. */
    public void updateContact(String phone, String location, String linkedinUrl) {
        this.phone = merge(this.phone, phone);
        this.location = merge(this.location, location);
        this.linkedinUrl = merge(this.linkedinUrl, linkedinUrl);
    }

    public void changeSource(CandidateSource source) {
        this.source = source;
    }

    public void changeConsent(boolean consentGiven) {
        this.consentGiven = consentGiven;
    }

    public void recordActivity() {
        lastActivityAt = Instant.now();
    }

    private static String merge(String current, String update) {
        if (update == null) {
            return current;
        }
        return update.isBlank() ? null : update.strip();
    }

    public String getFirstName() {
        return firstName;
    }

    public String getLastName() {
        return lastName;
    }

    public String getFullName() {
        return firstName + " " + lastName;
    }

    public String getEmail() {
        return email;
    }

    public String getPhone() {
        return phone;
    }

    public String getLocation() {
        return location;
    }

    public String getLinkedinUrl() {
        return linkedinUrl;
    }

    public CandidateSource getSource() {
        return source;
    }

    public UUID getLatestResumeId() {
        return latestResumeId;
    }

    public ResumeStatus getResumeStatus() {
        return resumeStatus;
    }

    public boolean isConsentGiven() {
        return consentGiven;
    }

    public Instant getLastActivityAt() {
        return lastActivityAt;
    }
}
