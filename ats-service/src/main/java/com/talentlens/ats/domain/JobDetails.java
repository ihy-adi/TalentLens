package com.talentlens.ats.domain;

import java.util.List;
import java.util.UUID;

/** The editable part of a job. Skill names must already be canonical taxonomy names. */
public record JobDetails(
        String title,
        String department,
        String location,
        EmploymentType employmentType,
        String description,
        int minYearsExperience,
        UUID hiringManagerId,
        List<SkillSpec> skills) {

    public record SkillSpec(String name, SkillRequirement requirement, int importance) {
    }
}
