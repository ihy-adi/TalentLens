package com.talentlens.resume.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.talentlens.common.ids.Uuids;
import com.talentlens.common.tracing.TraceIds;
import com.talentlens.resume.domain.Resume;
import com.talentlens.resume.domain.ResumeStatus;
import com.talentlens.resume.domain.parsing.EducationLevel;
import com.talentlens.resume.domain.parsing.ParsedProfile;
import com.talentlens.resume.domain.parsing.Section;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Resumes and their parsed content. Plain SQL instead of JPA: the table doubles as the parsing
 * queue ({@code FOR UPDATE SKIP LOCKED}), and parsed rows are written once and replaced as a whole.
 */
@Repository
public class ResumeRepository {

    private static final String COLUMNS = """
            id, candidate_id, storage_key, original_filename, content_type, size_bytes, status, parse_attempts,
            error_message, uploaded_by, uploaded_at, parsed_at, trace_id""";

    private final JdbcClient jdbc;

    public ResumeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Resume resume, String sha256) {
        jdbc.sql("""
                        INSERT INTO resume (id, candidate_id, storage_key, original_filename, content_type,
                                            size_bytes, sha256, status, uploaded_by, trace_id)
                        VALUES (:id, :candidateId, :key, :filename, :contentType, :size, :sha256, :status, :uploadedBy,
                                :traceId)
                        """)
                .param("id", resume.id()).param("candidateId", resume.candidateId())
                .param("key", resume.storageKey()).param("filename", resume.originalFilename())
                .param("contentType", resume.contentType()).param("size", resume.sizeBytes())
                .param("sha256", sha256).param("status", resume.status().name())
                .param("uploadedBy", resume.uploadedBy()).param("traceId", resume.traceId())
                .update();
    }

    public Optional<Resume> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM resume WHERE id = :id").param("id", id)
                .query(ResumeRepository::map).optional();
    }

    public Optional<Resume> findByContent(UUID candidateId, String sha256) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM resume WHERE candidate_id = :candidateId AND sha256 = :sha256")
                .param("candidateId", candidateId).param("sha256", sha256)
                .query(ResumeRepository::map).optional();
    }

    public List<Resume> findByCandidate(UUID candidateId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM resume WHERE candidate_id = :id ORDER BY uploaded_at DESC, id DESC")
                .param("id", candidateId).query(ResumeRepository::map).list();
    }

    /**
     * Takes the next resume to parse, or one whose worker stopped responding. The returned attempt
     * number identifies this claim: {@link #finish} refuses results from an older one.
     */
    public Optional<Resume> claimNext(Duration lease) {
        return jdbc.sql("""
                        UPDATE resume SET status = 'PARSING', parse_attempts = parse_attempts + 1,
                                          next_attempt_at = now() + make_interval(secs => :lease)
                        WHERE id = (SELECT id FROM resume
                                    WHERE status IN ('UPLOADED', 'PARSING') AND next_attempt_at <= now()
                                    ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                        RETURNING\s""" + COLUMNS)
                .param("lease", lease.toSeconds())
                .query(ResumeRepository::map).optional();
    }

    /** @return {@code false} when the resume was erased or claimed again in the meantime */
    public boolean finish(Resume claim, ResumeStatus status, String error) {
        return jdbc.sql("""
                        UPDATE resume SET status = :status, error_message = :error,
                                          parsed_at = CASE WHEN :status = 'PARSED' THEN now() END
                        WHERE id = :id AND status = 'PARSING' AND parse_attempts = :attempt
                        """)
                .param("status", status.name()).param("error", error)
                .param("id", claim.id()).param("attempt", claim.parseAttempts())
                .update() == 1;
    }

    /** Puts a claimed resume back in the queue. */
    public void retryLater(Resume claim, Duration delay) {
        jdbc.sql("""
                        UPDATE resume SET status = 'UPLOADED', next_attempt_at = now() + make_interval(secs => :delay)
                        WHERE id = :id AND status = 'PARSING' AND parse_attempts = :attempt
                        """)
                .param("delay", delay.toSeconds()).param("id", claim.id()).param("attempt", claim.parseAttempts())
                .update();
    }

    /** Puts a claimed resume back without counting the attempt, for failures that are not the document's fault. */
    public void release(Resume claim, Duration delay) {
        jdbc.sql("""
                        UPDATE resume SET status = 'UPLOADED', parse_attempts = parse_attempts - 1,
                                          next_attempt_at = now() + make_interval(secs => :delay)
                        WHERE id = :id AND status = 'PARSING' AND parse_attempts = :attempt
                        """)
                .param("delay", delay.toSeconds()).param("id", claim.id()).param("attempt", claim.parseAttempts())
                .update();
    }

    /** @return {@code false} when the resume is still waiting or being parsed */
    public boolean requeue(UUID id) {
        return jdbc.sql("""
                        UPDATE resume SET status = 'UPLOADED', parse_attempts = 0, next_attempt_at = now(),
                                          error_message = NULL, parsed_at = NULL, trace_id = :traceId
                        WHERE id = :id AND status IN ('PARSED', 'FAILED')
                        """)
                .param("id", id).param("traceId", TraceIds.current()).update() == 1;
    }

    /** Replaces whatever an earlier parse stored. */
    public void saveProfile(UUID resumeId, ParsedProfile profile) {
        jdbc.sql("DELETE FROM parsed_resume WHERE resume_id = :id").param("id", resumeId).update();
        jdbc.sql("""
                        INSERT INTO parsed_resume (resume_id, raw_text, anonymized_text, anonymized_job_titles,
                                                   total_years_experience,
                                                   highest_education_level, parser_version)
                        VALUES (:id, :raw, :anonymized, :titles, :years, :level, :version)
                        """)
                .param("id", resumeId).param("raw", profile.rawText()).param("anonymized", profile.anonymizedText())
                .param("titles", profile.anonymizedJobTitles().toArray(String[]::new))
                .param("years", profile.totalYearsExperience()).param("level", name(profile.highestEducationLevel()))
                .param("version", profile.parserVersion())
                .update();
        for (ParsedProfile.ExtractedSkill skill : profile.skills()) {
            jdbc.sql("""
                            INSERT INTO resume_skill (id, resume_id, skill_name, confidence, source_section, mention_count)
                            VALUES (:id, :resumeId, :name, :confidence, :section, :count)
                            """)
                    .param("id", Uuids.v7()).param("resumeId", resumeId).param("name", skill.name())
                    .param("confidence", skill.confidence()).param("section", skill.sourceSection().name())
                    .param("count", skill.mentionCount())
                    .update();
        }
        int position = 0;
        for (ParsedProfile.Experience job : profile.experience()) {
            jdbc.sql("""
                            INSERT INTO resume_experience (id, resume_id, position, company, title, start_date, end_date)
                            VALUES (:id, :resumeId, :position, :company, :title, :start, :end)
                            """)
                    .param("id", Uuids.v7()).param("resumeId", resumeId).param("position", position++)
                    .param("company", job.company()).param("title", job.title())
                    .param("start", job.startDate()).param("end", job.endDate())
                    .update();
        }
        position = 0;
        for (ParsedProfile.Education degree : profile.education()) {
            jdbc.sql("""
                            INSERT INTO resume_education (id, resume_id, position, institution, degree, level,
                                                          field_of_study, graduation_year)
                            VALUES (:id, :resumeId, :position, :institution, :degree, :level, :field, :year)
                            """)
                    .param("id", Uuids.v7()).param("resumeId", resumeId).param("position", position++)
                    .param("institution", degree.institution()).param("degree", degree.degree())
                    .param("level", degree.level().name()).param("field", degree.fieldOfStudy())
                    .param("year", degree.graduationYear())
                    .update();
        }
    }

    public Optional<ParsedProfile> findProfile(UUID resumeId) {
        List<ParsedProfile.ExtractedSkill> skills = jdbc.sql("""
                        SELECT * FROM resume_skill WHERE resume_id = :id ORDER BY confidence DESC, skill_name
                        """)
                .param("id", resumeId)
                .query((rs, row) -> new ParsedProfile.ExtractedSkill(rs.getString("skill_name"),
                        rs.getBigDecimal("confidence"), Section.valueOf(rs.getString("source_section")),
                        rs.getInt("mention_count")))
                .list();
        List<ParsedProfile.Experience> experience = jdbc.sql(
                        "SELECT * FROM resume_experience WHERE resume_id = :id ORDER BY position")
                .param("id", resumeId)
                .query((rs, row) -> new ParsedProfile.Experience(rs.getString("company"), rs.getString("title"),
                        rs.getObject("start_date", LocalDate.class),
                        rs.getObject("end_date", LocalDate.class)))
                .list();
        List<ParsedProfile.Education> education = jdbc.sql(
                        "SELECT * FROM resume_education WHERE resume_id = :id ORDER BY position")
                .param("id", resumeId)
                .query((rs, row) -> new ParsedProfile.Education(rs.getString("institution"), rs.getString("degree"),
                        EducationLevel.valueOf(rs.getString("level")), rs.getString("field_of_study"),
                        rs.getObject("graduation_year", Integer.class)))
                .list();
        return jdbc.sql("SELECT * FROM parsed_resume WHERE resume_id = :id").param("id", resumeId)
                .query((rs, row) -> new ParsedProfile(rs.getString("raw_text"), rs.getString("anonymized_text"),
                        List.of((String[]) rs.getArray("anonymized_job_titles").getArray()), skills, rs.getBigDecimal("total_years_experience"), experience, education,
                        level(rs.getString("highest_education_level")), rs.getString("parser_version")))
                .optional();
    }

    /** Also drops outbox rows, because ResumeParsed events hold the anonymized resume text. */
    public void deleteByCandidate(UUID candidateId) {
        // Waits for a worker that is just saving its result, so its event is visible to the next delete.
        jdbc.sql("SELECT id FROM resume WHERE candidate_id = :id FOR UPDATE")
                .param("id", candidateId).query(UUID.class).list();
        jdbc.sql("DELETE FROM outbox_events WHERE aggregate_id IN (SELECT id FROM resume WHERE candidate_id = :id)")
                .param("id", candidateId).update();
        jdbc.sql("DELETE FROM resume WHERE candidate_id = :id").param("id", candidateId).update();
    }

    private static Resume map(ResultSet rs, int row) throws SQLException {
        return new Resume(rs.getObject("id", UUID.class), rs.getObject("candidate_id", UUID.class),
                rs.getString("storage_key"), rs.getString("original_filename"), rs.getString("content_type"),
                rs.getLong("size_bytes"), ResumeStatus.valueOf(rs.getString("status")), rs.getInt("parse_attempts"),
                rs.getString("error_message"), rs.getObject("uploaded_by", UUID.class),
                instant(rs, "uploaded_at"), instant(rs, "parsed_at"), rs.getString("trace_id"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String name(EducationLevel level) {
        return level == null ? null : level.name();
    }

    private static EducationLevel level(String name) {
        return name == null ? null : EducationLevel.valueOf(name);
    }
}
