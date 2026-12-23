package com.talentlens.matching.infrastructure;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.talentlens.matching.domain.CandidateProfile;
import com.talentlens.matching.domain.JobProfile;
import com.talentlens.matching.domain.SkillRequirement;
import com.talentlens.matching.domain.Weights;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The inputs of scoring: jobs, candidate profiles and weights. */
@Repository
public class ProfileRepository {

    private static final long INPUT_LOCK = 0x7A1E_4713L;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ProfileRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Take this first in every transaction that changes an input. Two such changes running at once would not
     * see each other: a new application could miss the resume or weights saved at the same moment and keep a
     * wrong score. Events arrive one at a time per consumer, so little waiting is added.
     */
    public void lockInputs() {
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) AS locked").param("key", INPUT_LOCK)
                .query(Integer.class).single();
    }

    public Optional<JobProfile> findJob(UUID jobId) {
        return jdbc.sql("SELECT * FROM job_profile WHERE job_id = :id").param("id", jobId)
                .query((rs, row) -> new JobProfile(rs.getObject("job_id", UUID.class), rs.getString("title"),
                        rs.getString("description"), skills(rs.getString("required_skills")),
                        skills(rs.getString("preferred_skills")), rs.getInt("min_years_experience"),
                        rs.getString("status"), rs.getObject("hiring_manager_id", UUID.class),
                        rs.getLong("source_version")))
                .optional();
    }

    public void saveJob(JobProfile job) {
        jdbc.sql("""
                        INSERT INTO job_profile (job_id, title, description, required_skills, preferred_skills,
                                                 min_years_experience, status, hiring_manager_id, source_version)
                        VALUES (:id, :title, :description, CAST(:required AS jsonb), CAST(:preferred AS jsonb),
                                :years, :status, :manager, :version)
                        ON CONFLICT (job_id) DO UPDATE SET
                            title = excluded.title, description = excluded.description,
                            required_skills = excluded.required_skills, preferred_skills = excluded.preferred_skills,
                            min_years_experience = excluded.min_years_experience, status = excluded.status,
                            hiring_manager_id = excluded.hiring_manager_id, source_version = excluded.source_version
                        """)
                .param("id", job.jobId()).param("title", job.title()).param("description", job.description())
                .param("required", json.writeValueAsString(job.requiredSkills()))
                .param("preferred", json.writeValueAsString(job.preferredSkills()))
                .param("years", job.minYearsExperience()).param("status", job.status())
                .param("manager", job.hiringManagerId()).param("version", job.version())
                .update();
    }

    public Map<UUID, CandidateProfile> findCandidates(Set<UUID> candidateIds) {
        return jdbc.sql("SELECT * FROM candidate_profile WHERE candidate_id = ANY(:ids)")
                .param("ids", candidateIds.toArray(UUID[]::new))
                .query((rs, row) -> new CandidateProfile(rs.getObject("candidate_id", UUID.class),
                        rs.getObject("resume_id", UUID.class), rs.getBoolean("readable"),
                        strings(rs, "skills"), rs.getBigDecimal("total_years_experience"),
                        rs.getString("highest_education_level"), strings(rs, "job_titles"),
                        rs.getString("anonymized_text"), rs.getString("parser_version")))
                .list().stream().collect(Collectors.toMap(CandidateProfile::candidateId, Function.identity()));
    }

    /**
     * Keeps the newest readable resume; resume IDs are time-ordered. An unreadable resume is only
     * recorded when the candidate has nothing better.
     *
     * @return whether the profile changed
     */
    public boolean saveCandidate(CandidateProfile candidate) {
        return jdbc.sql("""
                        INSERT INTO candidate_profile AS p (candidate_id, resume_id, readable, skills,
                                                            total_years_experience, highest_education_level,
                                                            job_titles, anonymized_text, parser_version)
                        VALUES (:id, :resumeId, :readable, :skills, :years, :education, :titles, :text, :parser)
                        ON CONFLICT (candidate_id) DO UPDATE SET
                            resume_id = excluded.resume_id, readable = excluded.readable, skills = excluded.skills,
                            total_years_experience = excluded.total_years_experience,
                            highest_education_level = excluded.highest_education_level,
                            job_titles = excluded.job_titles, anonymized_text = excluded.anonymized_text,
                            parser_version = excluded.parser_version
                        WHERE excluded.readable AND (NOT p.readable OR excluded.resume_id >= p.resume_id)
                        """)
                .param("id", candidate.candidateId()).param("resumeId", candidate.resumeId())
                .param("readable", candidate.readable())
                .param("skills", candidate.skills().toArray(String[]::new))
                .param("years", candidate.totalYearsExperience())
                .param("education", candidate.highestEducationLevel())
                .param("titles", candidate.jobTitles().toArray(String[]::new))
                .param("text", candidate.anonymizedText()).param("parser", candidate.parserVersion())
                .update() == 1;
    }

    public void eraseCandidate(UUID candidateId) {
        jdbc.sql("INSERT INTO erased_candidate (candidate_id) VALUES (:id) ON CONFLICT DO NOTHING")
                .param("id", candidateId).update();
        jdbc.sql("DELETE FROM candidate_profile WHERE candidate_id = :id").param("id", candidateId).update();
    }

    public boolean isErased(UUID candidateId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM erased_candidate WHERE candidate_id = :id)")
                .param("id", candidateId).query(Boolean.class).single();
    }

    /** The job's own weights, or the global default. */
    public EffectiveWeights findWeights(UUID jobId) {
        return jdbc.sql("""
                        SELECT * FROM scoring_weights WHERE job_id = :id OR job_id IS NULL
                        ORDER BY job_id NULLS LAST LIMIT 1
                        """)
                .param("id", jobId)
                .query((rs, row) -> new EffectiveWeights(new Weights(rs.getBigDecimal("required_skills_weight"),
                        rs.getBigDecimal("preferred_skills_weight"), rs.getBigDecimal("experience_weight"),
                        rs.getBigDecimal("text_relevance_weight")), rs.getObject("job_id") != null))
                .single();
    }

    /** @param jobId {@code null} for the global default */
    public void saveWeights(UUID jobId, Weights weights, UUID updatedBy) {
        jdbc.sql("""
                        INSERT INTO scoring_weights (job_id, required_skills_weight, preferred_skills_weight,
                                                     experience_weight, text_relevance_weight, updated_by)
                        VALUES (CAST(:id AS uuid), :required, :preferred, :experience, :text, :user)
                        ON CONFLICT (job_id) DO UPDATE SET
                            required_skills_weight = excluded.required_skills_weight,
                            preferred_skills_weight = excluded.preferred_skills_weight,
                            experience_weight = excluded.experience_weight,
                            text_relevance_weight = excluded.text_relevance_weight,
                            updated_by = excluded.updated_by, updated_at = now()
                        """)
                .param("id", jobId).param("required", weights.requiredSkills())
                .param("preferred", weights.preferredSkills()).param("experience", weights.experience())
                .param("text", weights.textRelevance()).param("user", updatedBy)
                .update();
    }

    /** @return whether the job had weights of its own */
    public boolean deleteWeights(UUID jobId) {
        return jdbc.sql("DELETE FROM scoring_weights WHERE job_id = :id").param("id", jobId).update() == 1;
    }

    public record EffectiveWeights(Weights weights, boolean jobSpecific) {
    }

    private List<SkillRequirement> skills(String value) {
        return json.readValue(value, new TypeReference<>() { });
    }

    static List<String> strings(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        return List.of((String[]) array.getArray());
    }
}
