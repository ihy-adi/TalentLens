package com.talentlens.matching.infrastructure;

import java.time.Duration;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Candidates whose search document still has to be written or removed. Survives search outages. */
@Repository
public class IndexTasks {

    private static final String ON_CONFLICT = " ON CONFLICT (candidate_id) DO UPDATE"
            + " SET revision = excluded.revision, due_at = excluded.due_at";

    private final JdbcClient jdbc;

    public IndexTasks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void request(UUID candidateId) {
        jdbc.sql("INSERT INTO index_task (candidate_id) VALUES (:id)" + ON_CONFLICT).param("id", candidateId).update();
    }

    public int requestAll() {
        return jdbc.sql("INSERT INTO index_task (candidate_id) SELECT candidate_id FROM candidate_profile WHERE readable"
                + ON_CONFLICT).update();
    }

    public long lastRevision() {
        return jdbc.sql("SELECT last_value FROM index_revision").query(Long.class).single();
    }

    /** Of these candidates, those whose document is not up to date. */
    public Set<UUID> pending(Collection<UUID> candidateIds) {
        return Set.copyOf(jdbc.sql("SELECT candidate_id FROM index_task WHERE candidate_id = ANY(:ids)")
                .param("ids", candidateIds.toArray(UUID[]::new)).query(UUID.class).list());
    }

    /** The task comes back after the lease unless it is completed. */
    public Optional<Task> claim(Duration lease) {
        return jdbc.sql("""
                        UPDATE index_task SET due_at = now() + make_interval(secs => :lease)
                        WHERE candidate_id = (SELECT candidate_id FROM index_task WHERE due_at <= now()
                                              ORDER BY due_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                        RETURNING candidate_id, revision
                        """)
                .param("lease", lease.toSeconds())
                .query((rs, row) -> new Task(rs.getObject("candidate_id", UUID.class), rs.getLong("revision")))
                .optional();
    }

    /** Keeps the task when it was requested again meanwhile. */
    public void complete(Task task) {
        jdbc.sql("DELETE FROM index_task WHERE candidate_id = :id AND revision = :revision")
                .param("id", task.candidateId()).param("revision", task.revision()).update();
    }

    public void retryLater(Task task, Duration delay) {
        jdbc.sql("""
                        UPDATE index_task SET due_at = now() + make_interval(secs => :delay)
                        WHERE candidate_id = :id AND revision = :revision
                        """)
                .param("delay", delay.toSeconds()).param("id", task.candidateId())
                .param("revision", task.revision()).update();
    }

    public record Task(UUID candidateId, long revision) {
    }
}
