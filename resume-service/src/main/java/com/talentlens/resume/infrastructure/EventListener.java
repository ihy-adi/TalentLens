package com.talentlens.resume.infrastructure;

import java.util.UUID;

import com.talentlens.common.events.EventEnvelope;
import com.talentlens.common.events.Topics;
import com.talentlens.common.kafka.EventReader;
import com.talentlens.common.outbox.ProcessedEvents;
import com.talentlens.resume.application.ResumeService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Keeps access data current from ATS and interview events, and erases resumes when ats-service erases a candidate. */
@Component
public class EventListener {

    private final EventReader events;
    private final ProcessedEvents processedEvents;
    private final CandidateAccess access;
    private final ResumeService resumes;

    public EventListener(EventReader events, ProcessedEvents processedEvents, CandidateAccess access,
                            ResumeService resumes) {
        this.events = events;
        this.processedEvents = processedEvents;
        this.access = access;
        this.resumes = resumes;
    }

    @KafkaListener(topics = {Topics.ATS_JOB, Topics.ATS_APPLICATION, Topics.ATS_CANDIDATE,
            Topics.EVALUATION_INTERVIEW})
    @Transactional
    public void on(String message) {
        EventEnvelope event = events.read(message);
        if (!processedEvents.markProcessed(event.eventId(), event.eventType())) {
            return;
        }
        switch (event.eventType()) {
            case "JobPublished", "JobUpdated", "JobClosed" -> {
                JobEvent job = events.payload(event, JobEvent.class);
                access.saveJob(job.jobId(), job.hiringManagerId(), job.version());
            }
            case "ApplicationSubmitted" -> {
                ApplicationSubmitted application = events.payload(event, ApplicationSubmitted.class);
                access.lock(application.candidateId());
                if (!access.isErased(application.candidateId())) {
                    access.saveApplication(application.applicationId(), application.jobId(), application.candidateId());
                }
            }
            case "InterviewScheduled", "InterviewCancelled" -> {
                Interview interview = events.payload(event, Interview.class);
                access.lock(interview.candidateId());
                if (access.isErased(interview.candidateId())) {
                    return;
                }
                if (event.eventType().equals("InterviewCancelled")) {
                    access.cancelInterview(interview.interviewId(), interview.candidateId(), interview.interviewerId());
                } else {
                    access.saveInterview(interview.interviewId(), interview.candidateId(), interview.interviewerId());
                }
            }
            case "CandidateDeleted" -> resumes.erase(event.aggregateId());
            default -> {
                // Other events do not affect resumes.
            }
        }
    }

    private record JobEvent(UUID jobId, UUID hiringManagerId, long version) {
    }

    private record ApplicationSubmitted(UUID applicationId, UUID jobId, UUID candidateId) {
    }

    private record Interview(UUID interviewId, UUID candidateId, UUID interviewerId) {
    }
}
