package com.talentlens.ats.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.talentlens.common.error.ApiException;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A job posting. Lifecycle: {@code DRAFT → OPEN → CLOSED}. */
@Entity
@Table(name = "job")
public class Job extends AuditedEntity {

    @Column(nullable = false)
    private String title;

    private String department;

    private String location;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private EmploymentType employmentType;

    @Column(nullable = false, columnDefinition = "text")
    private String description;

    @Column(nullable = false)
    private int minYearsExperience;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private JobStatus status = JobStatus.DRAFT;

    private UUID hiringManagerId;

    @Column(nullable = false, updatable = false)
    private UUID createdBy;

    private Instant publishedAt;

    @Version
    private Long version;

    @OneToMany(mappedBy = "job", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<JobSkill> skills = new ArrayList<>();

    protected Job() {
    }

    public Job(JobDetails details, UUID createdBy) {
        this.createdBy = createdBy;
        apply(details);
    }

    public void update(JobDetails details) {
        if (status == JobStatus.CLOSED) {
            throw ApiException.businessRule("job-closed", "Job is closed", "A closed job cannot be edited.");
        }
        apply(details);
        touch();
    }

    public void publish() {
        changeStatus(JobStatus.DRAFT, JobStatus.OPEN);
        publishedAt = Instant.now();
    }

    public void close() {
        changeStatus(JobStatus.OPEN, JobStatus.CLOSED);
    }

    private void changeStatus(JobStatus expected, JobStatus target) {
        if (status != expected) {
            throw ApiException.businessRule("invalid-job-status", "Invalid job status change",
                    "Cannot move job from " + status + " to " + target + ".");
        }
        status = target;
    }

    private void apply(JobDetails details) {
        title = details.title();
        department = details.department();
        location = details.location();
        employmentType = details.employmentType();
        description = details.description();
        minYearsExperience = details.minYearsExperience();
        hiringManagerId = details.hiringManagerId();
        applySkills(details.skills());
    }

    // Updates rows in place. Hibernate flushes inserts before deletes, so clearing and re-adding
    // the list would violate UNIQUE (job_id, skill_name) for every skill that stays.
    private void applySkills(List<JobDetails.SkillSpec> specs) {
        Map<String, JobDetails.SkillSpec> wanted = new LinkedHashMap<>();
        for (JobDetails.SkillSpec spec : specs) {
            if (wanted.putIfAbsent(spec.name(), spec) != null) {
                throw ApiException.businessRule("duplicate-skill", "Duplicate skill",
                        "Skill '" + spec.name() + "' is listed more than once (aliases count as the same skill).");
            }
        }
        skills.removeIf(skill -> !wanted.containsKey(skill.getSkillName()));
        for (JobSkill skill : skills) {
            skill.update(wanted.remove(skill.getSkillName()));
        }
        wanted.values().forEach(spec -> skills.add(new JobSkill(this, spec)));
    }

    /** Required skills first, then by descending importance and name. */
    public List<JobSkill> getSkills() {
        return skills.stream()
                .sorted(Comparator.comparing(JobSkill::getRequirement)
                        .thenComparing(Comparator.comparingInt(JobSkill::getImportance).reversed())
                        .thenComparing(JobSkill::getSkillName))
                .toList();
    }

    public String getTitle() {
        return title;
    }

    public String getDepartment() {
        return department;
    }

    public String getLocation() {
        return location;
    }

    public EmploymentType getEmploymentType() {
        return employmentType;
    }

    public String getDescription() {
        return description;
    }

    public int getMinYearsExperience() {
        return minYearsExperience;
    }

    public JobStatus getStatus() {
        return status;
    }

    public UUID getHiringManagerId() {
        return hiringManagerId;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public long getVersion() {
        return version == null ? 0 : version;
    }
}
