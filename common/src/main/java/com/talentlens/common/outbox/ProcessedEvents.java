package com.talentlens.common.outbox;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Consumer-side de-duplication. Call {@link #markProcessed} in the same transaction as the
 * consumer's side effects and skip the event when it returns {@code false}:
 *
 * <pre>{@code
 * @Transactional
 * void on(EventEnvelope event) {
 *     if (!processedEvents.markProcessed(event.eventId(), event.eventType())) {
 *         return;
 *     }
 *     // apply the change
 * }
 * }</pre>
 */
public class ProcessedEvents {

    private final JdbcClient jdbc;

    public ProcessedEvents(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    /** @return {@code true} the first time an event ID is seen, {@code false} for duplicates */
    public boolean markProcessed(UUID eventId, String eventType) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException(
                    "Processed events must be recorded inside the consumer's transaction");
        }
        int inserted = jdbc.sql("""
                        INSERT INTO processed_events (event_id, event_type)
                        VALUES (:eventId, :eventType)
                        ON CONFLICT (event_id) DO NOTHING
                        """)
                .param("eventId", eventId)
                .param("eventType", eventType)
                .update();
        return inserted == 1;
    }
}
