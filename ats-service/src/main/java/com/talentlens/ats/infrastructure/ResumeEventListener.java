package com.talentlens.ats.infrastructure;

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

/** Shows the latest resume and its parse status on the candidate. */
@Component
public class ResumeEventListener {

    private final EventReader events;
    private final ProcessedEvents processedEvents;
    private final JdbcClient jdbc;

    public ResumeEventListener(EventReader events, ProcessedEvents processedEvents, JdbcClient jdbc) {
        this.events = events;
        this.processedEvents = processedEvents;
        this.jdbc = jdbc;
    }

    @KafkaListener(topics = Topics.RESUME)
    @Transactional
    public void on(String message) {
        EventEnvelope event = events.read(message);
        ResumeStatus status = switch (event.eventType()) {
            case "ResumeUploaded" -> ResumeStatus.UPLOADED;
            case "ResumeParsed" -> ResumeStatus.PARSED;
            case "ResumeParsingFailed" -> ResumeStatus.FAILED;
            default -> null;
        };
        if (status == null || !processedEvents.markProcessed(event.eventId(), event.eventType())) {
            return;
        }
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
}
