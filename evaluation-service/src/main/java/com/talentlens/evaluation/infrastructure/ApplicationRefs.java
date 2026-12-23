package com.talentlens.evaluation.infrastructure;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** What this service knows about jobs, applications and erased candidates from ats-service events. */
@Repository
public class ApplicationRefs {

    private final JdbcClient jdbc;

    public ApplicationRefs(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Versions make this safe for events that arrive late or twice. */
    public void saveJob(UUID jobId, UUID hiringManagerId, long version) {
        jdbc.sql("""
                        INSERT INTO job_ref (job_id, hiring_manager_id, source_version)
                        VALUES (:jobId, :managerId, :version)
                        ON CONFLICT (job_id) DO UPDATE
                            SET hiring_manager_id = excluded.hiring_manager_id, source_version = excluded.source_version
                            WHERE job_ref.source_version < excluded.source_version
                        """)
                .param("jobId", jobId).param("managerId", hiringManagerId).param("version", version)
                .update();
    }

    public void saveApplication(UUID applicationId, UUID jobId, UUID candidateId, UUID resumeId, long version) {
        jdbc.sql("""
                        INSERT INTO application_ref (application_id, job_id, candidate_id, resume_id, stage, source_version)
                        VALUES (:id, :jobId, :candidateId, :resumeId,
                                coalesce((SELECT stage FROM early_stage WHERE application_id = :id), 'APPLIED'),
                                coalesce((SELECT source_version FROM early_stage WHERE application_id = :id), :version))
                        ON CONFLICT (application_id) DO NOTHING
                        """)
                .param("id", applicationId).param("jobId", jobId).param("candidateId", candidateId)
                .param("resumeId", resumeId).param("version", version)
                .update();
        jdbc.sql("DELETE FROM early_stage WHERE application_id = :id").param("id", applicationId).update();
    }

    public void changeStage(UUID applicationId, String stage, long version) {
        jdbc.sql("""
                        UPDATE application_ref SET stage = :stage, source_version = :version
                        WHERE application_id = :id AND source_version < :version
                        """)
                .param("stage", stage).param("version", version).param("id", applicationId).update();
        jdbc.sql("""
                        INSERT INTO early_stage (application_id, stage, source_version)
                        SELECT :id, :stage, :version
                        WHERE NOT EXISTS (SELECT 1 FROM application_ref WHERE application_id = :id)
                        ON CONFLICT (application_id) DO UPDATE
                            SET stage = excluded.stage, source_version = excluded.source_version
                            WHERE early_stage.source_version < excluded.source_version
                        """)
                .param("id", applicationId).param("stage", stage).param("version", version).update();
    }

    public boolean jobExists(UUID jobId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM job_ref WHERE job_id = :id)").param("id", jobId)
                .query(Boolean.class).single();
    }

    public boolean isManagedBy(UUID jobId, UUID userId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM job_ref WHERE job_id = :id AND hiring_manager_id = :userId)")
                .param("id", jobId).param("userId", userId).query(Boolean.class).single();
    }

    /** Held while a job's template is replaced, so that no interview starts with a version being removed. */
    public void lockJob(UUID jobId) {
        jdbc.sql("SELECT job_id FROM job_ref WHERE job_id = :id FOR UPDATE").param("id", jobId)
                .query(UUID.class).optional();
    }

    public Optional<ApplicationRef> findApplication(UUID applicationId) {
        return application(applicationId, "");
    }

    /** Serializes all changes to one application's interviews and scorecards, and its erasure. */
    public Optional<ApplicationRef> lockApplication(UUID applicationId) {
        return application(applicationId, " FOR UPDATE");
    }

    private Optional<ApplicationRef> application(UUID applicationId, String suffix) {
        return jdbc.sql("SELECT application_id, job_id, candidate_id, stage FROM application_ref"
                        + " WHERE application_id = :id" + suffix)
                .param("id", applicationId)
                .query((rs, row) -> new ApplicationRef(rs.getObject("application_id", UUID.class),
                        rs.getObject("job_id", UUID.class), rs.getObject("candidate_id", UUID.class),
                        rs.getString("stage")))
                .optional();
    }

    /** Until the transaction ends, an application is either seen by the erasure or refused because of it. */
    public void lockCandidate(UUID candidateId) {
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:id, 0))) AS locked")
                .param("id", candidateId.toString()).query(Integer.class).single();
    }

    public boolean isErased(UUID candidateId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM erased_candidate WHERE candidate_id = :id)")
                .param("id", candidateId).query(Boolean.class).single();
    }

    /** Removes the candidate's interviews and scorecards, and events about them that were not sent yet. */
    public void erase(UUID candidateId) {
        jdbc.sql("INSERT INTO erased_candidate (candidate_id) VALUES (:id) ON CONFLICT DO NOTHING")
                .param("id", candidateId).update();
        // Waits for a scorecard that is just being submitted, so that its event is visible to the next delete.
        UUID[] applications = jdbc.sql("""
                        SELECT application_id FROM application_ref WHERE candidate_id = :id
                        ORDER BY application_id FOR UPDATE
                        """)
                .param("id", candidateId).query(UUID.class).list().toArray(UUID[]::new);
        jdbc.sql("""
                        DELETE FROM outbox_events
                        WHERE aggregate_id = ANY(:ids)
                           OR aggregate_id IN (SELECT id FROM interview WHERE application_id = ANY(:ids))
                        """)
                .param("ids", applications).update();
        jdbc.sql("DELETE FROM application_ref WHERE candidate_id = :id").param("id", candidateId).update();
    }

    public record ApplicationRef(UUID applicationId, UUID jobId, UUID candidateId, String stage) {

        public boolean isActive() {
            return !stage.equals("HIRED") && !stage.equals("REJECTED") && !stage.equals("WITHDRAWN");
        }
    }
}
