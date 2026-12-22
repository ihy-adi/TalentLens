package com.talentlens.ats.domain;

import static com.talentlens.ats.domain.ApplicationTest.assertProblem;
import static com.talentlens.ats.domain.SkillRequirement.PREFERRED;
import static com.talentlens.ats.domain.SkillRequirement.REQUIRED;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import com.talentlens.ats.domain.JobDetails.SkillSpec;
import org.junit.jupiter.api.Test;

class JobTest {

    @Test
    void movesFromDraftToOpenToClosedOnly() {
        Job job = job();
        assertProblem(job::close, "invalid-job-status");

        job.publish();
        assertThat(job.getStatus()).isEqualTo(JobStatus.OPEN);
        assertThat(job.getPublishedAt()).isNotNull();
        assertProblem(job::publish, "invalid-job-status");

        job.close();
        assertProblem(job::close, "invalid-job-status");
        assertProblem(job::publish, "invalid-job-status");
        assertProblem(() -> job.update(details()), "job-closed");
    }

    @Test
    void updateKeepsExistingSkillRowsAndDropsMissingOnes() {
        Job job = job(new SkillSpec("java", REQUIRED, 5), new SkillSpec("aws", PREFERRED, 2));
        UUID javaRow = job.getSkills().getFirst().getId();

        job.update(details(new SkillSpec("kafka", REQUIRED, 4), new SkillSpec("java", REQUIRED, 3)));

        assertThat(job.getSkills()).extracting(JobSkill::getSkillName).containsExactly("kafka", "java");
        assertThat(job.getSkills().get(1).getId()).isEqualTo(javaRow);
        assertThat(job.getSkills().get(1).getImportance()).isEqualTo(3);
    }

    @Test
    void refusesTheSameSkillTwice() {
        assertProblem(() -> job(new SkillSpec("java", REQUIRED, 5), new SkillSpec("java", PREFERRED, 1)),
                "duplicate-skill");
    }

    static Job jobManagedBy(UUID managerId) {
        return new Job(new JobDetails("Backend Engineer", null, null, EmploymentType.FULL_TIME, "Build things", 3,
                managerId, List.of()), UUID.randomUUID());
    }

    static Job job(SkillSpec... skills) {
        return new Job(details(skills), UUID.randomUUID());
    }

    private static JobDetails details(SkillSpec... skills) {
        return new JobDetails("Backend Engineer", null, null, EmploymentType.FULL_TIME, "Build things", 3, null,
                List.of(skills));
    }
}
