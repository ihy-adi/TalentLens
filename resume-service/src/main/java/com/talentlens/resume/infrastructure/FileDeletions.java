package com.talentlens.resume.infrastructure;

import java.time.Duration;
import java.util.UUID;

import com.talentlens.common.ids.Uuids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Deletes erased candidates' files. Requests are stored in the erasing transaction and kept until the
 * object store confirms, so an outage delays the deletion but cannot lose it.
 */
@Component
public class FileDeletions {

    /** An upload that raced the erasure may write its file after the first pass; this one catches it. */
    private static final Duration SECOND_PASS = Duration.ofMinutes(10);
    private static final Duration RETRY = Duration.ofSeconds(30);

    private final JdbcClient jdbc;
    private final ResumeStorage storage;

    public FileDeletions(JdbcClient jdbc, ResumeStorage storage) {
        this.jdbc = jdbc;
        this.storage = storage;
    }

    /** Call inside the transaction that erases the candidate. */
    public void request(UUID candidateId) {
        for (Duration delay : new Duration[] {Duration.ZERO, SECOND_PASS}) {
            jdbc.sql("""
                            INSERT INTO file_deletion (id, candidate_id, due_at)
                            VALUES (:id, :candidateId, now() + make_interval(secs => :delay))
                            """)
                    .param("id", Uuids.v7()).param("candidateId", candidateId).param("delay", delay.toSeconds())
                    .update();
        }
    }

    /** @return {@code false} when nothing was due */
    public boolean deleteNext() {
        // Postponed first, so a failure or crash leaves the request in place for a later retry.
        var due = jdbc.sql("""
                        UPDATE file_deletion SET due_at = now() + make_interval(secs => :retry)
                        WHERE id = (SELECT id FROM file_deletion WHERE due_at <= now()
                                    ORDER BY due_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                        RETURNING id, candidate_id
                        """)
                .param("retry", RETRY.toSeconds())
                .query((rs, row) -> new Request(rs.getObject("id", UUID.class), rs.getObject("candidate_id", UUID.class)))
                .optional();
        due.ifPresent(request -> {
            storage.deleteAll(request.candidateId());
            jdbc.sql("DELETE FROM file_deletion WHERE id = :id").param("id", request.id()).update();
        });
        return due.isPresent();
    }

    private record Request(UUID id, UUID candidateId) {
    }
}
