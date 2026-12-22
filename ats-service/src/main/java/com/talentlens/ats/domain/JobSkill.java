package com.talentlens.ats.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "job_skill")
public class JobSkill extends AbstractEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_id", nullable = false, updatable = false)
    private Job job;

    @Column(nullable = false, updatable = false)
    private String skillName;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private SkillRequirement requirement;

    @JdbcTypeCode(SqlTypes.SMALLINT)
    @Column(nullable = false)
    private int importance;

    protected JobSkill() {
    }

    JobSkill(Job job, JobDetails.SkillSpec spec) {
        this.job = job;
        this.skillName = spec.name();
        update(spec);
    }

    void update(JobDetails.SkillSpec spec) {
        this.requirement = spec.requirement();
        this.importance = spec.importance();
    }

    public String getSkillName() {
        return skillName;
    }

    public SkillRequirement getRequirement() {
        return requirement;
    }

    public int getImportance() {
        return importance;
    }
}
