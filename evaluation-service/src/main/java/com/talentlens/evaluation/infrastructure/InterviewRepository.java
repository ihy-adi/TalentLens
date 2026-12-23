package com.talentlens.evaluation.infrastructure;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import com.talentlens.evaluation.domain.Interview;
import com.talentlens.evaluation.domain.InterviewStatus;
import com.talentlens.evaluation.domain.InterviewType;
import com.talentlens.evaluation.domain.Rating;
import com.talentlens.evaluation.domain.Recommendation;
import com.talentlens.evaluation.domain.Scorecard;
import com.talentlens.evaluation.domain.ScorecardStatus;
import com.talentlens.evaluation.domain.ScorecardTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Interviews, each with its one scorecard. */
@Repository
public class InterviewRepository {

    private static final String INTERVIEW = """
            SELECT i.id AS interview_id, i.application_id, i.interviewer_id, i.interview_type, i.scheduled_at,
                   i.status AS interview_status, a.job_id, a.candidate_id, a.resume_id,
                   s.id AS scorecard_id, s.template_id, s.status AS scorecard_status, s.recommendation, s.summary,
                   s.score, s.submitted_at, s.version
            FROM interview i
            JOIN application_ref a ON a.application_id = i.application_id
            JOIN scorecard s ON s.interview_id = i.id
            """;

    private final JdbcClient jdbc;
    private final TemplateRepository templates;

    public InterviewRepository(JdbcClient jdbc, TemplateRepository templates) {
        this.jdbc = jdbc;
        this.templates = templates;
    }

    /** Creates the interview with an empty draft scorecard. */
    public void insert(Interview interview, UUID scorecardId, UUID templateId, UUID createdBy) {
        jdbc.sql("""
                        INSERT INTO interview (id, application_id, interviewer_id, interview_type, scheduled_at, created_by)
                        VALUES (:id, :applicationId, :interviewerId, :type, :scheduledAt, :createdBy)
                        """)
                .param("id", interview.id()).param("applicationId", interview.applicationId())
                .param("interviewerId", interview.interviewerId()).param("type", interview.type().name())
                .param("scheduledAt", utc(interview.scheduledAt())).param("createdBy", createdBy).update();
        jdbc.sql("INSERT INTO scorecard (id, interview_id, template_id) VALUES (:id, :interviewId, :templateId)")
                .param("id", scorecardId).param("interviewId", interview.id()).param("templateId", templateId).update();
    }

    public Optional<InterviewRow> find(UUID interviewId) {
        return jdbc.sql(INTERVIEW + " WHERE i.id = :id").param("id", interviewId)
                .query(InterviewRepository::row).optional();
    }

    public void reschedule(UUID interviewId, Instant scheduledAt) {
        jdbc.sql("UPDATE interview SET scheduled_at = :at WHERE id = :id").param("at", utc(scheduledAt))
                .param("id", interviewId).update();
    }

    public void changeStatus(UUID interviewId, InterviewStatus status) {
        jdbc.sql("UPDATE interview SET status = :status WHERE id = :id").param("status", status.name())
                .param("id", interviewId).update();
    }

    /** Each filter applies unless it is {@code null}. */
    public List<InterviewRow> list(Filter filter, int limit, long offset) {
        return filtered(INTERVIEW, filter, " ORDER BY i.scheduled_at DESC, i.id LIMIT :limit OFFSET :offset")
                .param("limit", limit).param("offset", offset).query(InterviewRepository::row).list();
    }

    public long count(Filter filter) {
        return filtered("SELECT count(*) FROM interview i JOIN application_ref a ON a.application_id = i.application_id",
                filter, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filtered(String select, Filter filter, String suffix) {
        return jdbc.sql(select + "\n" + """
                        WHERE (CAST(:applicationId AS uuid) IS NULL OR i.application_id = :applicationId)
                          AND (CAST(:interviewerId AS uuid) IS NULL OR i.interviewer_id = :interviewerId)
                          AND (CAST(:managerId AS uuid) IS NULL OR EXISTS (
                              SELECT 1 FROM job_ref j WHERE j.job_id = a.job_id AND j.hiring_manager_id = :managerId))
                        """ + suffix)
                .param("applicationId", filter.applicationId()).param("interviewerId", filter.interviewerId())
                .param("managerId", filter.managerId());
    }

    public Optional<Scorecard> findScorecard(UUID scorecardId) {
        return scorecards(jdbc.sql(INTERVIEW + " WHERE s.id = :id").param("id", scorecardId)).stream().findFirst();
    }

    /** In the order they were submitted. */
    public List<Scorecard> findSubmitted(UUID applicationId) {
        return scorecards(jdbc.sql(INTERVIEW + """
                        WHERE i.application_id = :id AND s.status = 'SUBMITTED' ORDER BY s.submitted_at, s.id
                        """).param("id", applicationId));
    }

    /** Drafts of interviews that were not cancelled. */
    public int countPending(UUID applicationId) {
        return jdbc.sql("""
                        SELECT count(*) FROM interview i JOIN scorecard s ON s.interview_id = i.id
                        WHERE i.application_id = :id AND i.status <> 'CANCELLED' AND s.status = 'DRAFT'
                        """)
                .param("id", applicationId).query(Integer.class).single();
    }

    public Assignment findAssignment(UUID applicationId, UUID interviewerId) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE s.status = 'DRAFT') AS open,
                               count(*) FILTER (WHERE s.status = 'SUBMITTED') AS submitted
                        FROM interview i JOIN scorecard s ON s.interview_id = i.id
                        WHERE i.application_id = :id AND i.interviewer_id = :interviewerId AND i.status <> 'CANCELLED'
                        """)
                .param("id", applicationId).param("interviewerId", interviewerId)
                .query((rs, row) -> new Assignment(rs.getInt("open"), rs.getInt("submitted"))).single();
    }

    public void save(Scorecard scorecard) {
        jdbc.sql("""
                        UPDATE scorecard SET status = :status, recommendation = :recommendation, summary = :summary,
                                             score = :score, submitted_at = :submittedAt, version = :version
                        WHERE id = :id
                        """)
                .param("status", scorecard.status().name())
                .param("recommendation", scorecard.recommendation() == null ? null : scorecard.recommendation().name())
                .param("summary", scorecard.summary()).param("score", scorecard.score())
                .param("submittedAt", scorecard.submittedAt() == null ? null : utc(scorecard.submittedAt()))
                .param("version", scorecard.version()).param("id", scorecard.id()).update();
        jdbc.sql("DELETE FROM scorecard_rating WHERE scorecard_id = :id").param("id", scorecard.id()).update();
        for (Rating rating : scorecard.ratings()) {
            jdbc.sql("""
                            INSERT INTO scorecard_rating (scorecard_id, competency_id, rating, evidence)
                            VALUES (:id, :competencyId, :rating, :evidence)
                            """)
                    .param("id", scorecard.id()).param("competencyId", rating.competencyId())
                    .param("rating", rating.rating()).param("evidence", rating.evidence()).update();
        }
    }

    private List<Scorecard> scorecards(JdbcClient.StatementSpec query) {
        List<ScorecardRow> rows = query.query((rs, n) -> {
            String recommendation = rs.getString("recommendation");
            OffsetDateTime submittedAt = rs.getObject("submitted_at", OffsetDateTime.class);
            return new ScorecardRow(row(rs, n), rs.getObject("template_id", UUID.class),
                    recommendation == null ? null : Recommendation.valueOf(recommendation), rs.getString("summary"),
                    rs.getBigDecimal("score"), submittedAt == null ? null : submittedAt.toInstant(),
                    rs.getLong("version"));
        }).list();
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, ScorecardTemplate> used = templates.findAll(rows.stream().map(ScorecardRow::templateId)
                .collect(Collectors.toSet()));
        Map<UUID, List<Rating>> ratings = jdbc.sql("""
                        SELECT r.* FROM scorecard_rating r JOIN template_competency c ON c.id = r.competency_id
                        WHERE r.scorecard_id = ANY(:ids) ORDER BY c.display_order
                        """)
                .param("ids", rows.stream().map(row -> row.interview().scorecardId()).toArray(UUID[]::new))
                .query((rs, n) -> Map.entry(rs.getObject("scorecard_id", UUID.class),
                        new Rating(rs.getObject("competency_id", UUID.class), rs.getInt("rating"),
                                rs.getString("evidence"))))
                .list().stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        return rows.stream().map(row -> new Scorecard(row.interview().scorecardId(), row.interview().interview(),
                used.get(row.templateId()), row.interview().scorecardStatus(),
                ratings.getOrDefault(row.interview().scorecardId(), List.of()), row.recommendation(), row.summary(),
                row.score(), row.submittedAt(), row.version())).toList();
    }

    private static InterviewRow row(ResultSet rs, int n) throws SQLException {
        return new InterviewRow(new Interview(rs.getObject("interview_id", UUID.class),
                rs.getObject("application_id", UUID.class), rs.getObject("job_id", UUID.class),
                rs.getObject("candidate_id", UUID.class), rs.getObject("resume_id", UUID.class),
                rs.getObject("interviewer_id", UUID.class), InterviewType.valueOf(rs.getString("interview_type")),
                rs.getObject("scheduled_at", OffsetDateTime.class).toInstant(),
                InterviewStatus.valueOf(rs.getString("interview_status"))),
                rs.getObject("scorecard_id", UUID.class), ScorecardStatus.valueOf(rs.getString("scorecard_status")));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public record InterviewRow(Interview interview, UUID scorecardId, ScorecardStatus scorecardStatus) {
    }

    public record Filter(UUID applicationId, UUID interviewerId, UUID managerId) {
    }

    /** One person's scorecards for one application, without cancelled interviews. */
    public record Assignment(int open, int submitted) {

        public boolean exists() {
            return open + submitted > 0;
        }

        /** With two interviews both must be submitted, or the second would be influenced by what others wrote. */
        public boolean mayReadOthers() {
            return submitted > 0 && open == 0;
        }
    }

    private record ScorecardRow(InterviewRow interview, UUID templateId, Recommendation recommendation,
                                String summary, BigDecimal score, Instant submittedAt, long version) {
    }
}
