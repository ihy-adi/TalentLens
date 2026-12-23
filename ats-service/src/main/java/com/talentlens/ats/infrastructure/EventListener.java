package com.talentlens.ats.infrastructure;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import com.talentlens.ats.domain.ResumeStatus;
import com.talentlens.common.events.EventEnvelope;
import com.talentlens.common.events.Topics;
import com.talentlens.common.kafka.EventReader;
import com.talentlens.common.outbox.ProcessedEvents;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Shows the latest resume and its parse status on the candidate. Uploads, interviews and feedback also
 * count as activity, so that {@code RetentionJob} does not erase somebody other services still work with.
 */
@Component
public class EventListener {

    private final EventReader events;
    private final ProcessedEvents processedEvents;
    private final JdbcClient jdbc;

    public EventListener(EventReader events, ProcessedEvents processedEvents, JdbcClient jdbc) {
        this.events = events;
        this.processedEvents = processedEvents;
        this.jdbc = jdbc;
    }

    @KafkaListener(topics = {Topics.RESUME, Topics.EVALUATION_INTERVIEW, Topics.EVALUATION_SCORECARD})
    @Transactional
    public void on(String message) {
        EventEnvelope event = events.read(message);
        if (!processedEvents.markProcessed(event.eventId(), event.eventType())) {
            return;
        }
        switch (event.eventType()) {
            case "ResumeUploaded" -> {
                showStatus(event, ResumeStatus.UPLOADED);
                recordActivity(events.payload(event, CandidateEvent.class).candidateId(), event.occurredAt());
            }
            case "ResumeParsed" -> showStatus(event, ResumeStatus.PARSED);
            case "ResumeParsingFailed" -> showStatus(event, ResumeStatus.FAILED);
            case "InterviewScheduled", "InterviewCancelled" ->
                    recordActivity(events.payload(event, CandidateEvent.class).candidateId(), event.occurredAt());
            case "ScorecardSubmitted" -> jdbc.sql("SELECT candidate_id FROM application WHERE id = :id")
                    .param("id", event.aggregateId()).query(UUID.class).optional()
                    .ifPresent(candidateId -> recordActivity(candidateId, event.occurredAt()));
            default -> {
                // Other events do not concern candidates here.
            }
        }
    }

    /** Uses the time of the event, so that one read late or again does not count as new activity. */
    private void recordActivity(UUID candidateId, Instant occurredAt) {
        jdbc.sql("UPDATE candidate SET last_activity_at = :at WHERE id = :id AND last_activity_at < :at")
                .param("at", OffsetDateTime.ofInstant(occurredAt, ZoneOffset.UTC)).param("id", candidateId).update();
    }

    private void showStatus(EventEnvelope event, ResumeStatus status) {
        ResumeEvent resume = events.payload(event, ResumeEvent.class);
        // Events about different resumes can arrive out of order. Resume IDs are UUIDv7, so a greater
        // ID is a newer upload, and news about an older one is ignored.
        jdbc.sql("""
                        UPDATE candidate SET latest_resume_id = :resumeId, resume_status = :status
                        WHERE id = :candidateId AND (latest_resume_id IS NULL OR latest_resume_id <= :resumeId)
                        """)
                .param("resumeId", resume.resumeId())
                .param("status", status.name())
                .param("candidateId", resume.candidateId())
                .update();
    }

    private record ResumeEvent(UUID resumeId, UUID candidateId) {
    }

    private record CandidateEvent(UUID candidateId) {
    }
}
