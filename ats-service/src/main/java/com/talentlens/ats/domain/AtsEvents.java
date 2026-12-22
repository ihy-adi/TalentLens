package com.talentlens.ats.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.talentlens.common.events.DomainEvent;
import com.talentlens.common.events.Topics;

/**
 * Events published by this service. Record names are the wire {@code eventType}. Payloads never
 * contain personal data: candidates appear only as opaque IDs. {@code version} grows with every change
 * to the aggregate, so consumers can ignore an event older than what they already have.
 */
public final class AtsEvents {

    private AtsEvents() {
    }

    public record SkillRequirementPayload(String name, int importance) {
    }

    private interface JobEvent extends DomainEvent {

        UUID jobId();

        @Override
        default String topic() {
            return Topics.ATS_JOB;
        }

        @Override
        default UUID aggregateId() {
            return jobId();
        }
    }

    public record JobPublished(UUID jobId, String title, String description, int minYearsExperience,
                               List<SkillRequirementPayload> requiredSkills,
                               List<SkillRequirementPayload> preferredSkills,
                               JobStatus status, UUID hiringManagerId, long version) implements JobEvent {

        public static JobPublished of(Job job) {
            return new JobPublished(job.getId(), job.getTitle(), job.getDescription(), job.getMinYearsExperience(),
                    skills(job, SkillRequirement.REQUIRED), skills(job, SkillRequirement.PREFERRED),
                    job.getStatus(), job.getHiringManagerId(), job.getVersion());
        }
    }

    public record JobUpdated(UUID jobId, String title, String description, int minYearsExperience,
                             List<SkillRequirementPayload> requiredSkills,
                             List<SkillRequirementPayload> preferredSkills,
                             JobStatus status, UUID hiringManagerId, long version) implements JobEvent {

        public static JobUpdated of(Job job) {
            return new JobUpdated(job.getId(), job.getTitle(), job.getDescription(), job.getMinYearsExperience(),
                    skills(job, SkillRequirement.REQUIRED), skills(job, SkillRequirement.PREFERRED),
                    job.getStatus(), job.getHiringManagerId(), job.getVersion());
        }
    }

    public record JobClosed(UUID jobId, String title, String description, int minYearsExperience,
                            List<SkillRequirementPayload> requiredSkills,
                            List<SkillRequirementPayload> preferredSkills,
                            JobStatus status, UUID hiringManagerId, long version) implements JobEvent {

        public static JobClosed of(Job job) {
            return new JobClosed(job.getId(), job.getTitle(), job.getDescription(), job.getMinYearsExperience(),
                    skills(job, SkillRequirement.REQUIRED), skills(job, SkillRequirement.PREFERRED),
                    job.getStatus(), job.getHiringManagerId(), job.getVersion());
        }
    }

    public record CandidateCreated(UUID candidateId) implements DomainEvent {

        @Override
        public String topic() {
            return Topics.ATS_CANDIDATE;
        }

        @Override
        public UUID aggregateId() {
            return candidateId;
        }
    }

    public record CandidateDeleted(UUID candidateId) implements DomainEvent {

        @Override
        public String topic() {
            return Topics.ATS_CANDIDATE;
        }

        @Override
        public UUID aggregateId() {
            return candidateId;
        }
    }

    public record ApplicationSubmitted(UUID applicationId, UUID jobId, UUID candidateId, UUID resumeId,
                                       Instant appliedAt, long version) implements DomainEvent {

        @Override
        public String topic() {
            return Topics.ATS_APPLICATION;
        }

        @Override
        public UUID aggregateId() {
            return applicationId;
        }
    }

    public record ApplicationStageChanged(UUID applicationId, UUID jobId, ApplicationStage fromStage,
                                          ApplicationStage toStage, Instant changedAt, long version) implements DomainEvent {

        @Override
        public String topic() {
            return Topics.ATS_APPLICATION;
        }

        @Override
        public UUID aggregateId() {
            return applicationId;
        }
    }

    private static List<SkillRequirementPayload> skills(Job job, SkillRequirement requirement) {
        return job.getSkills().stream()
                .filter(skill -> skill.getRequirement() == requirement)
                .map(skill -> new SkillRequirementPayload(skill.getSkillName(), skill.getImportance()))
                .toList();
    }
}
