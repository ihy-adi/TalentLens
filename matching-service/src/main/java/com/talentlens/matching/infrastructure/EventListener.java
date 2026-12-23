package com.talentlens.matching.infrastructure;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.talentlens.common.events.EventEnvelope;
import com.talentlens.common.events.Topics;
import com.talentlens.common.kafka.EventReader;
import com.talentlens.common.outbox.ProcessedEvents;
import com.talentlens.matching.application.MatchingInputs;
import com.talentlens.matching.domain.CandidateProfile;
import com.talentlens.matching.domain.JobProfile;
import com.talentlens.matching.domain.SkillRequirement;
import com.talentlens.matching.domain.Stage;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Feeds job, application and resume events into {@link MatchingInputs}. */
@Component
public class EventListener {

    private final EventReader events;
    private final ProcessedEvents processedEvents;
    private final MatchingInputs inputs;

    public EventListener(EventReader events, ProcessedEvents processedEvents, MatchingInputs inputs) {
        this.events = events;
        this.processedEvents = processedEvents;
        this.inputs = inputs;
    }

    @KafkaListener(topics = {Topics.ATS_JOB, Topics.ATS_APPLICATION, Topics.ATS_CANDIDATE, Topics.RESUME})
    @Transactional
    public void on(String message) {
        EventEnvelope event = events.read(message);
        if (!processedEvents.markProcessed(event.eventId(), event.eventType())) {
            return;
        }
        switch (event.eventType()) {
            case "JobPublished", "JobUpdated", "JobClosed" -> {
                JobEvent job = events.payload(event, JobEvent.class);
                inputs.jobChanged(new JobProfile(job.jobId(), job.title(), job.description(), job.requiredSkills(),
                        job.preferredSkills(), job.minYearsExperience(), job.status(), job.hiringManagerId(),
                        job.version()));
            }
            case "ApplicationSubmitted" -> {
                ApplicationSubmitted a = events.payload(event, ApplicationSubmitted.class);
                inputs.applied(a.applicationId(), a.jobId(), a.candidateId(), a.appliedAt(), a.version());
            }
            case "ApplicationStageChanged" -> {
                StageChanged change = events.payload(event, StageChanged.class);
                inputs.stageChanged(change.applicationId(), change.toStage(), change.version());
            }
            case "ResumeParsed" -> {
                ResumeParsed resume = events.payload(event, ResumeParsed.class);
                inputs.resumeProcessed(new CandidateProfile(resume.candidateId(), resume.resumeId(), true,
                        resume.skills(), resume.totalYearsExperience(), resume.highestEducationLevel(),
                        resume.jobTitles(), resume.anonymizedText(), resume.parserVersion()));
            }
            case "ResumeParsingFailed" -> {
                ResumeFailed resume = events.payload(event, ResumeFailed.class);
                inputs.resumeProcessed(new CandidateProfile(resume.candidateId(), resume.resumeId(), false, List.of(),
                        BigDecimal.ZERO, null, List.of(), "", null));
            }
            case "CandidateDeleted" -> inputs.candidateErased(event.aggregateId());
            default -> {
                // Other events do not affect matching.
            }
        }
    }

    private record JobEvent(UUID jobId, String title, String description, int minYearsExperience,
                            List<SkillRequirement> requiredSkills, List<SkillRequirement> preferredSkills,
                            String status, UUID hiringManagerId, long version) {
    }

    private record ApplicationSubmitted(UUID applicationId, UUID jobId, UUID candidateId, Instant appliedAt,
                                        long version) {
    }

    private record StageChanged(UUID applicationId, Stage toStage, long version) {
    }

    private record ResumeParsed(UUID resumeId, UUID candidateId, List<String> skills, BigDecimal totalYearsExperience,
                                String highestEducationLevel, List<String> jobTitles, String anonymizedText,
                                String parserVersion) {
    }

    private record ResumeFailed(UUID resumeId, UUID candidateId) {
    }
}
