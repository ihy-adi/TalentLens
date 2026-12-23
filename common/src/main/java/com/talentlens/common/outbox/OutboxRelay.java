package com.talentlens.common.outbox;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.sql.DataSource;

import com.talentlens.common.events.EventEnvelope;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes unpublished outbox rows to Kafka in creation order. Rows are locked with
 * {@code FOR UPDATE SKIP LOCKED}, so several service instances can run the relay at once.
 * Delivery is at-least-once: consumers must de-duplicate with {@link ProcessedEvents}.
 */
public class OutboxRelay {

    public static final String TRACE_ID_HEADER = "traceId";

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactionTemplate;
    private final KafkaOperations<String, String> kafka;
    private final JsonMapper jsonMapper;
    private final OutboxProperties properties;

    public OutboxRelay(DataSource dataSource, PlatformTransactionManager transactionManager,
                       KafkaOperations<String, String> kafka, JsonMapper jsonMapper, OutboxProperties properties) {
        this.jdbc = JdbcClient.create(dataSource);
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.kafka = kafka;
        this.jsonMapper = jsonMapper;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${talentlens.outbox.relay-interval:500ms}")
    public void relayScheduled() {
        try {
            relay();
        } catch (RuntimeException ex) {
            // Runs every 500 ms, so keep a database outage to one line per run; the stack trace is at debug.
            log.warn("Outbox relay run failed; unpublished events will be retried: {}", ex.toString());
            log.debug("Outbox relay failure", ex);
        }
    }

    /** @return number of events published in this run */
    public int relay() {
        Integer published = transactionTemplate.execute(status -> {
            List<OutboxRow> rows = jdbc.sql("""
                            SELECT id, aggregate_type, aggregate_id, event_type, event_version,
                                   payload::text AS payload, trace_id, created_at
                            FROM outbox_events
                            WHERE published_at IS NULL
                            ORDER BY created_at, id
                            LIMIT :limit
                            FOR UPDATE SKIP LOCKED
                            """)
                    .param("limit", properties.batchSize())
                    .query(OutboxRelay::mapRow)
                    .list();

            int sent = 0;
            for (OutboxRow row : rows) {
                if (!send(row)) {
                    // Stop at the first failure so later events for the same aggregate are not sent ahead of it.
                    break;
                }
                jdbc.sql("UPDATE outbox_events SET published_at = now() WHERE id = :id")
                        .param("id", row.id())
                        .update();
                sent++;
            }
            return sent;
        });
        return published == null ? 0 : published;
    }

    private boolean send(OutboxRow row) {
        EventEnvelope envelope = new EventEnvelope(row.id(), row.eventType(), row.eventVersion(),
                row.createdAt().toInstant(), row.aggregateId(), row.traceId(), jsonMapper.readTree(row.payload()));
        ProducerRecord<String, String> record = new ProducerRecord<>(row.topic(), row.aggregateId().toString(),
                jsonMapper.writeValueAsString(envelope));
        record.headers().add("eventId", row.id().toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("eventType", row.eventType().getBytes(StandardCharsets.UTF_8));
        if (row.traceId() != null) {
            record.headers().add(TRACE_ID_HEADER, row.traceId().getBytes(StandardCharsets.UTF_8));
        }
        try {
            kafka.send(record).get(properties.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException ex) {
            log.warn("Could not publish outbox event {} ({}) to {}; will retry", row.id(), row.eventType(),
                    row.topic(), ex);
            return false;
        }
    }

    private static OutboxRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new OutboxRow(
                rs.getObject("id", UUID.class),
                rs.getString("aggregate_type"),
                rs.getObject("aggregate_id", UUID.class),
                rs.getString("event_type"),
                rs.getInt("event_version"),
                rs.getString("payload"),
                rs.getString("trace_id"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private record OutboxRow(UUID id, String topic, UUID aggregateId, String eventType, int eventVersion,
                             String payload, String traceId, OffsetDateTime createdAt) {
    }
}
