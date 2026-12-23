package com.talentlens.matching.domain;

import java.util.List;
import java.util.UUID;

/** What scoring needs to know about a job. {@code version} is the job's version in ats-service. */
public record JobProfile(UUID jobId, String title, String description, List<SkillRequirement> requiredSkills,
                         List<SkillRequirement> preferredSkills, int minYearsExperience, String status,
                         UUID hiringManagerId, long version) {

    /** Changes to other fields, such as the title or the hiring manager, do not affect scores. */
    public boolean scoresLike(JobProfile other) {
        return description.equals(other.description) && requiredSkills.equals(other.requiredSkills)
                && preferredSkills.equals(other.preferredSkills) && minYearsExperience == other.minYearsExperience;
    }
}
