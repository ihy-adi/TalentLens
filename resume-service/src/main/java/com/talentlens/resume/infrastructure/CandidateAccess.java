package com.talentlens.resume.infrastructure;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** What this service knows about jobs, applications, interviews and erased candidates from events. */
@Repository
public class CandidateAccess {

    private final JdbcClient jdbc;

    public CandidateAccess(JdbcClient jdbc) {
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

    public void saveApplication(UUID applicationId, UUID jobId, UUID candidateId) {
        jdbc.sql("""
                        INSERT INTO application_ref (application_id, job_id, candidate_id)
                        VALUES (:applicationId, :jobId, :candidateId)
                        ON CONFLICT (application_id) DO NOTHING
                        """)
                .param("applicationId", applicationId).param("jobId", jobId).param("candidateId", candidateId)
                .update();
    }

    public boolean appliedToJobOf(UUID managerId, UUID candidateId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM application_ref a JOIN job_ref j ON j.job_id = a.job_id
                                       WHERE a.candidate_id = :candidateId AND j.hiring_manager_id = :managerId)
                        """)
                .param("candidateId", candidateId).param("managerId", managerId)
                .query(Boolean.class).single();
    }

    public void saveInterview(UUID interviewId, UUID candidateId, UUID interviewerId) {
        jdbc.sql("""
                        INSERT INTO interview_ref (interview_id, candidate_id, interviewer_id)
                        VALUES (:interviewId, :candidateId, :interviewerId)
                        ON CONFLICT (interview_id) DO NOTHING
                        """)
                .param("interviewId", interviewId).param("candidateId", candidateId)
                .param("interviewerId", interviewerId).update();
    }

    /** Also remembers interviews not known yet, so that their scheduling event cannot give access later. */
    public void cancelInterview(UUID interviewId, UUID candidateId, UUID interviewerId) {
        jdbc.sql("""
                        INSERT INTO interview_ref (interview_id, candidate_id, interviewer_id, cancelled)
                        VALUES (:interviewId, :candidateId, :interviewerId, true)
                        ON CONFLICT (interview_id) DO UPDATE SET cancelled = true
                        """)
                .param("interviewId", interviewId).param("candidateId", candidateId)
                .param("interviewerId", interviewerId).update();
    }

    public boolean interviews(UUID interviewerId, UUID candidateId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM interview_ref
                                       WHERE candidate_id = :candidateId AND interviewer_id = :interviewerId
                                         AND NOT cancelled)
                        """)
                .param("candidateId", candidateId).param("interviewerId", interviewerId)
                .query(Boolean.class).single();
    }

    /**
     * Serializes uploads and erasure of one candidate until the transaction ends, so an upload is
     * either seen by the erasure or refused because of it.
     */
    public void lock(UUID candidateId) {
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:id, 0))) AS locked")
                .param("id", candidateId.toString()).query(Integer.class).single();
    }

    public boolean isErased(UUID candidateId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM erased_candidate WHERE candidate_id = :id)")
                .param("id", candidateId).query(Boolean.class).single();
    }

    public void markErased(UUID candidateId) {
        jdbc.sql("INSERT INTO erased_candidate (candidate_id) VALUES (:id) ON CONFLICT DO NOTHING")
                .param("id", candidateId).update();
        jdbc.sql("DELETE FROM application_ref WHERE candidate_id = :id").param("id", candidateId).update();
        jdbc.sql("DELETE FROM interview_ref WHERE candidate_id = :id").param("id", candidateId).update();
    }
}
