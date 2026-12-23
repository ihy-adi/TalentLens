package com.talentlens.ats.application;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.talentlens.ats.domain.AtsEvents.CandidateDeleted;
import com.talentlens.common.outbox.OutboxPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Erases candidates nobody has worked with for a long time, here and in every other service. */
@Component
public class RetentionJob {

    private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);
    private static final int BATCH = 100;

    private final JdbcClient jdbc;
    private final OutboxPublisher outbox;
    private final TransactionTemplate tx;
    private final Period period;

    public RetentionJob(JdbcClient jdbc, OutboxPublisher outbox, TransactionTemplate tx,
                        @Value("${talentlens.retention.period}") Period period) {
        if (period.isNegative() || period.toTotalMonths() == 0 && period.getDays() < 1) {
            throw new IllegalArgumentException("talentlens.retention.period must be at least one day, for example 24m");
        }
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.tx = tx;
        this.period = period;
    }

    @Scheduled(initialDelayString = "1m", fixedRateString = "1h")
    void runScheduled() {
        try {
            int erased = run();
            if (erased > 0) {
                log.info("Erased {} candidates without activity for {}", erased, period);
            }
        } catch (RuntimeException ex) {
            log.warn("Retention run failed; the next run will try again: {}", ex.toString());
        }
    }

    /** @return number of erased candidates */
    public int run() {
        OffsetDateTime cutoff = OffsetDateTime.now(Clock.systemUTC()).minus(period);
        int total = 0;
        int erased;
        do {
            erased = eraseBatch(cutoff);
            total += erased;
        } while (erased == BATCH);
        return total;
    }

    /** Rows somebody is working with are locked and skipped; their activity is about to be renewed. */
    private int eraseBatch(OffsetDateTime cutoff) {
        Integer erased = tx.execute(status -> {
            List<UUID> ids = jdbc.sql("""
                            DELETE FROM candidate WHERE id IN (
                                SELECT id FROM candidate WHERE last_activity_at < :cutoff
                                ORDER BY last_activity_at LIMIT :limit FOR UPDATE SKIP LOCKED)
                            RETURNING id
                            """)
                    .param("cutoff", cutoff.withOffsetSameInstant(ZoneOffset.UTC)).param("limit", BATCH)
                    .query(UUID.class).list();
            ids.forEach(id -> outbox.publish(new CandidateDeleted(id)));
            return ids.size();
        });
        return erased == null ? 0 : erased;
    }
}
