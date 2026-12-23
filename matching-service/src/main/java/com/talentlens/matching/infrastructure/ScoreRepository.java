package com.talentlens.matching.infrastructure;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.talentlens.common.tracing.TraceIds;
import com.talentlens.matching.domain.MatchResult;
import com.talentlens.matching.domain.ScoreStatus;
import com.talentlens.matching.domain.Stage;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Applications with their scores; the table is also the queue of scores to compute. */
@Repository
public class ScoreRepository {

    private static final String FINAL_STAGES = "'HIRED', 'REJECTED', 'WITHDRAWN'";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ScoreRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** New applications are due for scoring at once. */
    public void addApplication(UUID applicationId, UUID jobId, UUID candidateId, Instant appliedAt, long version) {
        jdbc.sql("""
                        INSERT INTO match_score (application_id, job_id, candidate_id, stage, applied_at, source_version,
                                                 trace_id)
                        VALUES (:id, :jobId, :candidateId,
                                coalesce((SELECT stage FROM early_stage WHERE application_id = :id), 'APPLIED'), :appliedAt,
                                coalesce((SELECT source_version FROM early_stage WHERE application_id = :id), :version),
                                :traceId)
                        ON CONFLICT (application_id) DO NOTHING
                        """)
                .param("id", applicationId).param("jobId", jobId).param("candidateId", candidateId)
                .param("appliedAt", OffsetDateTime.ofInstant(appliedAt, ZoneOffset.UTC)).param("version", version)
                .param("traceId", TraceIds.current())
                .update();
        jdbc.sql("DELETE FROM early_stage WHERE application_id = :id").param("id", applicationId).update();
    }

    public void changeStage(UUID applicationId, Stage stage, long version) {
        jdbc.sql("""
                        UPDATE match_score SET stage = :stage, source_version = :version
                        WHERE application_id = :id AND source_version < :version
                        """)
                .param("stage", stage.name()).param("version", version).param("id", applicationId)
                .update();
        jdbc.sql("""
                        INSERT INTO early_stage (application_id, stage, source_version)
                        SELECT :id, :stage, :version
                        WHERE NOT EXISTS (SELECT 1 FROM match_score WHERE application_id = :id)
                        ON CONFLICT (application_id) DO UPDATE
                            SET stage = excluded.stage, source_version = excluded.source_version
                            WHERE early_stage.source_version < excluded.source_version
                        """)
                .param("id", applicationId).param("stage", stage.name()).param("version", version).update();
    }

    public int requestByJob(UUID jobId) {
        return request("job_id = :id", jobId);
    }

    public int requestByCandidate(UUID candidateId) {
        return request("candidate_id = :id", candidateId);
    }

    public int requestByDefaultWeights() {
        return request("CAST(:id AS uuid) IS NULL AND NOT EXISTS "
                + "(SELECT 1 FROM scoring_weights w WHERE w.job_id = match_score.job_id)", null);
    }

    private int request(String condition, UUID id) {
        return jdbc.sql("""
                        UPDATE match_score SET due_at = now(), revision = revision + 1, trace_id = :traceId,
                                               status = CASE status WHEN 'COMPUTED' THEN 'STALE' ELSE status END
                        WHERE stage NOT IN (%s) AND %s
                        """.formatted(FINAL_STAGES, condition))
                .param("id", id).param("traceId", TraceIds.current()).update();
    }

    /**
     * Claims due scores of one job. They come back after the lease unless saved. Candidates whose
     * search document is not up to date are left for later.
     */
    public List<Claim> claim(int limit, Duration lease) {
        return jdbc.sql("""
                        WITH ready AS (
                            SELECT s.application_id, s.job_id, s.due_at FROM match_score s
                            WHERE s.due_at <= now()
                              AND EXISTS (SELECT 1 FROM job_profile j WHERE j.job_id = s.job_id)
                              AND NOT EXISTS (SELECT 1 FROM index_task t WHERE t.candidate_id = s.candidate_id)
                        ), picked AS (
                            SELECT application_id FROM match_score
                            WHERE application_id IN (
                                SELECT application_id FROM ready
                                WHERE job_id = (SELECT job_id FROM ready ORDER BY due_at LIMIT 1)
                                ORDER BY due_at LIMIT :limit)
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE match_score s SET due_at = now() + make_interval(secs => :lease)
                        FROM picked WHERE s.application_id = picked.application_id
                        RETURNING s.application_id, s.job_id, s.candidate_id, s.revision, s.trace_id
                        """)
                .param("limit", limit).param("lease", lease.toSeconds())
                .query((rs, row) -> new Claim(rs.getObject("application_id", UUID.class),
                        rs.getObject("job_id", UUID.class), rs.getObject("candidate_id", UUID.class),
                        rs.getLong("revision"), rs.getString("trace_id")))
                .list();
    }

    public void retryLater(Claim claim, Duration delay) {
        jdbc.sql("""
                        UPDATE match_score SET due_at = now() + make_interval(secs => :delay)
                        WHERE application_id = :id AND revision = :revision
                        """)
                .param("delay", delay.toSeconds()).param("id", claim.applicationId())
                .param("revision", claim.revision()).update();
    }

    /** @return the previous total, or empty when the inputs changed meanwhile and nothing may be saved */
    public Optional<Previous> lockForSave(Claim claim) {
        return jdbc.sql("""
                        SELECT total_score, algorithm_version FROM match_score
                        WHERE application_id = :id AND revision = :revision FOR UPDATE
                        """)
                .param("id", claim.applicationId()).param("revision", claim.revision())
                .query((rs, row) -> new Previous(rs.getBigDecimal("total_score"), rs.getString("algorithm_version")))
                .optional();
    }

    public void saveResult(Claim claim, MatchResult result, UUID resumeId, long jobVersion, String algorithmVersion) {
        jdbc.sql("""
                        UPDATE match_score SET status = 'COMPUTED', total_score = :total, below_threshold = :below,
                            components = CAST(:components AS jsonb), explanation = :explanation, resume_id = :resumeId,
                            job_version = :jobVersion, algorithm_version = :algorithm, computed_at = now(), due_at = NULL
                        WHERE application_id = :id
                        """)
                .param("total", result.totalScore()).param("below", result.belowThreshold())
                .param("components", json.writeValueAsString(result.components()))
                .param("explanation", result.explanation().toArray(String[]::new)).param("resumeId", resumeId)
                .param("jobVersion", jobVersion).param("algorithm", algorithmVersion)
                .param("id", claim.applicationId())
                .update();
    }

    /** For applications without a readable resume; a later resume requests scoring again. */
    public void saveUnscored(Claim claim, ScoreStatus status, String reason) {
        jdbc.sql("UPDATE match_score SET status = :status, explanation = :reason, due_at = NULL WHERE application_id = :id")
                .param("status", status.name()).param("reason", new String[] {reason})
                .param("id", claim.applicationId()).update();
    }

    /** Also removes score events that were not sent yet. */
    public void deleteByCandidate(UUID candidateId) {
        // Waits for a result that is just being saved, so that its event is visible to the next delete.
        UUID[] applications = jdbc.sql("""
                        SELECT application_id FROM match_score WHERE candidate_id = :id ORDER BY application_id FOR UPDATE
                        """)
                .param("id", candidateId).query(UUID.class).list().toArray(UUID[]::new);
        jdbc.sql("DELETE FROM outbox_events WHERE aggregate_id = ANY(:ids)").param("ids", applications).update();
        jdbc.sql("DELETE FROM match_score WHERE candidate_id = :id").param("id", candidateId).update();
    }

    public Optional<Score> find(UUID applicationId) {
        return jdbc.sql("SELECT s.*, NULL::bigint AS position FROM match_score s WHERE application_id = :id")
                .param("id", applicationId).query(this::map).optional();
    }

    /**
     * Equal scores share a position. Filters hide applications without renumbering the others. Rejected and
     * withdrawn applications have no position.
     */
    public List<Score> rank(UUID jobId, Filter filter, int limit, long offset) {
        return ranking("SELECT *", " ORDER BY total_score DESC NULLS LAST, applied_at, application_id LIMIT :limit OFFSET :offset",
                jobId, filter).param("limit", limit).param("offset", offset).query(this::map).list();
    }

    public long count(UUID jobId, Filter filter) {
        return ranking("SELECT count(*)", "", jobId, filter).query(Long.class).single();
    }

    private JdbcClient.StatementSpec ranking(String select, String suffix, UUID jobId, Filter filter) {
        return jdbc.sql("""
                        WITH pool AS (
                            SELECT s.*, CASE WHEN total_score IS NOT NULL AND stage = ANY(:ranked)
                                             THEN rank() OVER (PARTITION BY stage = ANY(:ranked)
                                                               ORDER BY total_score DESC NULLS LAST) END AS position
                            FROM match_score s WHERE job_id = :jobId
                        )
                        %s FROM pool
                        WHERE stage = ANY(:stages)
                          AND (CAST(:minScore AS numeric) IS NULL OR total_score >= :minScore)
                          AND (:includeBelow OR NOT below_threshold)
                        """.formatted(select) + suffix)
                .param("jobId", jobId).param("stages", names(filter.stages())).param("ranked", names(Stage.ranked()))
                .param("minScore", filter.minScore()).param("includeBelow", filter.includeBelowThreshold());
    }

    private static String[] names(List<Stage> stages) {
        return stages.stream().map(Enum::name).toArray(String[]::new);
    }

    private Score map(ResultSet rs, int row) throws SQLException {
        String components = rs.getString("components");
        OffsetDateTime computedAt = rs.getObject("computed_at", OffsetDateTime.class);
        return new Score(rs.getObject("position", Long.class), rs.getObject("application_id", UUID.class),
                rs.getObject("job_id", UUID.class), rs.getObject("candidate_id", UUID.class),
                Stage.valueOf(rs.getString("stage")), ScoreStatus.valueOf(rs.getString("status")),
                rs.getBigDecimal("total_score"), rs.getBoolean("below_threshold"),
                components == null ? null : json.readValue(components, MatchResult.Components.class),
                Arrays.asList((String[]) rs.getArray("explanation").getArray()), rs.getObject("resume_id", UUID.class),
                rs.getObject("job_version", Long.class), rs.getString("algorithm_version"),
                computedAt == null ? null : computedAt.toInstant());
    }

    public record Claim(UUID applicationId, UUID jobId, UUID candidateId, long revision, String traceId) {
    }

    public record Previous(BigDecimal totalScore, String algorithmVersion) {
    }

    public record Filter(List<Stage> stages, BigDecimal minScore, boolean includeBelowThreshold) {
    }

    /** @param position place among the job's applicants, or {@code null} without a score */
    public record Score(Long position, UUID applicationId, UUID jobId, UUID candidateId, Stage stage,
                        ScoreStatus status, BigDecimal totalScore, boolean belowThreshold,
                        MatchResult.Components components, List<String> explanation, UUID resumeId, Long jobVersion,
                        String algorithmVersion, Instant computedAt) {
    }
}
