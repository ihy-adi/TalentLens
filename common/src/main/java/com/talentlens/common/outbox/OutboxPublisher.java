package com.talentlens.common.outbox;

import java.util.UUID;

import javax.sql.DataSource;

import com.talentlens.common.error.Problems;
import com.talentlens.common.events.DomainEvent;
import com.talentlens.common.ids.Uuids;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records an event in {@code outbox_events} as part of the caller's database transaction.
 * {@link OutboxRelay} publishes it to Kafka after the transaction commits, so an event is
 * published if and only if the business change was saved.
 */
public class OutboxPublisher {

    private final JdbcClient jdbc;
    private final JsonMapper jsonMapper;

    public OutboxPublisher(DataSource dataSource, JsonMapper jsonMapper) {
        this.jdbc = JdbcClient.create(dataSource);
        this.jsonMapper = jsonMapper;
    }

    /** @return the generated event ID */
    public UUID publish(DomainEvent event) {
        return publish(event.topic(), event.aggregateId(), event.eventType(), event.eventVersion(), event);
    }

    /**
     * @param topic stored in {@code aggregate_type}; topics are named per aggregate
     * @return the generated event ID
     */
    public UUID publish(String topic, UUID aggregateId, String eventType, int eventVersion, Object payload) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException(
                    "Outbox events must be written inside the transaction that makes the business change");
        }
        UUID eventId = Uuids.v7();
        // The column's default is the start of the transaction. The relay sends in this order, so the time must
        // be the actual one: several events of one transaction, or of one that waited for a lock, would swap.
        jdbc.sql("""
                        INSERT INTO outbox_events
                            (id, aggregate_type, aggregate_id, event_type, event_version, payload, trace_id,
                             created_at)
                        VALUES (:id, :topic, :aggregateId, :eventType, :eventVersion, CAST(:payload AS jsonb), :traceId,
                                clock_timestamp())
                        """)
                .param("id", eventId)
                .param("topic", topic)
                .param("aggregateId", aggregateId)
                .param("eventType", eventType)
                .param("eventVersion", eventVersion)
                .param("payload", jsonMapper.writeValueAsString(payload))
                .param("traceId", MDC.get(Problems.TRACE_ID_MDC_KEY))
                .update();
        return eventId;
    }
}
