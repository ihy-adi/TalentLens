package com.talentlens.evaluation.infrastructure;

import java.util.UUID;

import com.talentlens.common.events.EventEnvelope;
import com.talentlens.common.events.Topics;
import com.talentlens.common.kafka.EventReader;
import com.talentlens.common.outbox.ProcessedEvents;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Keeps the copies of jobs and applications current, and erases a candidate's feedback. */
@Component
public class EventListener {

    private final EventReader events;
    private final ProcessedEvents processedEvents;
    private final ApplicationRefs refs;

    public EventListener(EventReader events, ProcessedEvents processedEvents, ApplicationRefs refs) {
        this.events = events;
        this.processedEvents = processedEvents;
        this.refs = refs;
    }

    @KafkaListener(topics = {Topics.ATS_JOB, Topics.ATS_APPLICATION, Topics.ATS_CANDIDATE})
    @Transactional
    public void on(String message) {
        EventEnvelope event = events.read(message);
        if (!processedEvents.markProcessed(event.eventId(), event.eventType())) {
            return;
        }
        switch (event.eventType()) {
            case "JobPublished", "JobUpdated", "JobClosed" -> {
                JobEvent job = events.payload(event, JobEvent.class);
                refs.saveJob(job.jobId(), job.hiringManagerId(), job.version());
            }
            case "ApplicationSubmitted" -> {
                ApplicationSubmitted a = events.payload(event, ApplicationSubmitted.class);
                refs.lockCandidate(a.candidateId());
                if (!refs.isErased(a.candidateId())) {
                    refs.saveApplication(a.applicationId(), a.jobId(), a.candidateId(), a.resumeId(), a.version());
                }
            }
            case "ApplicationStageChanged" -> {
                StageChanged change = events.payload(event, StageChanged.class);
                refs.changeStage(change.applicationId(), change.toStage(), change.version());
            }
            case "CandidateDeleted" -> {
                refs.lockCandidate(event.aggregateId());
                refs.erase(event.aggregateId());
            }
            default -> {
                // Other events do not affect evaluations.
            }
        }
    }

    private record JobEvent(UUID jobId, UUID hiringManagerId, long version) {
    }

    private record ApplicationSubmitted(UUID applicationId, UUID jobId, UUID candidateId, UUID resumeId, long version) {
    }

    private record StageChanged(UUID applicationId, String toStage, long version) {
    }
}
