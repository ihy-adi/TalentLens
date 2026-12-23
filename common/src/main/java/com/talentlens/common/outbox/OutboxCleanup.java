package com.talentlens.common.outbox;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Removes events that were sent long ago, which otherwise pile up and keep data about people longer
 * than needed. IDs of processed events are kept longer than Kafka keeps messages: a message
 * that is read again must still be recognized as a duplicate.
 */
public class OutboxCleanup {

    private static final Logger log = LoggerFactory.getLogger(OutboxCleanup.class);

    private final JdbcClient jdbc;
    private final OutboxProperties properties;

    public OutboxCleanup(DataSource dataSource, OutboxProperties properties) {
        this.jdbc = JdbcClient.create(dataSource);
        this.properties = properties;
    }

    // A fixed rate runs on a thread of its own, unlike the relay's fixed delay, so it cannot hold up events.
    @Scheduled(initialDelayString = "1m", fixedRateString = "1h")
    public void cleanUp() {
        try {
            int sent = jdbc.sql("DELETE FROM outbox_events WHERE published_at < now() - make_interval(secs => :age)")
                    .param("age", properties.keepSent().toSeconds()).update();
            int processed = jdbc.sql("DELETE FROM processed_events WHERE processed_at < now() - make_interval(secs => :age)")
                    .param("age", properties.keepProcessed().toSeconds()).update();
            if (sent + processed > 0) {
                log.info("Removed {} sent events and {} processed event IDs", sent, processed);
            }
        } catch (RuntimeException ex) {
            log.warn("Event cleanup failed; the next run will try again: {}", ex.toString());
        }
    }
}
