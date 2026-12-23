package com.talentlens.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import com.talentlens.common.events.DomainEvent;
import com.talentlens.common.events.EventEnvelope;
import com.talentlens.common.kafka.TraceIdInterceptor;
import com.talentlens.common.tracing.TraceIds;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.flyway.locations=classpath:db/migration/common",
        // Driven manually below so the test controls timing.
        "talentlens.outbox.relay-interval=1h"
})
@Testcontainers
class OutboxIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17.12-alpine");

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.4.0");

    @Autowired
    OutboxPublisher publisher;
    @Autowired
    OutboxRelay relay;
    @Autowired
    ProcessedEvents processedEvents;
    @Autowired
    OutboxCleanup cleanup;
    @Autowired
    @Qualifier("outboxAgeMetric")
    MeterBinder outboxAgeMetric;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    JsonMapper jsonMapper;
    @Autowired
    KafkaConnectionDetails kafkaConnection;

    @Test
    void eventWrittenInTransactionIsRelayedToKafkaInEnvelope() {
        UUID applicationId = UUID.randomUUID();
        UUID eventId = tx.execute(status -> publisher.publish(new ApplicationSubmitted(applicationId, "job-1")));

        assertThat(relay.relay()).isEqualTo(1);
        assertThat(relay.relay()).isZero();

        ConsumerRecord<String, String> record = pollOne("ats.application");
        assertThat(record.key()).isEqualTo(applicationId.toString());

        EventEnvelope envelope = jsonMapper.readValue(record.value(), EventEnvelope.class);
        assertThat(envelope.eventId()).isEqualTo(eventId);
        assertThat(envelope.eventType()).isEqualTo("ApplicationSubmitted");
        assertThat(envelope.eventVersion()).isEqualTo(1);
        assertThat(envelope.aggregateId()).isEqualTo(applicationId);
        assertThat(jsonMapper.treeToValue(envelope.payload(), ApplicationSubmitted.class))
                .isEqualTo(new ApplicationSubmitted(applicationId, "job-1"));
    }

    @Test
    void traceIdTravelsWithTheEvent() {
        UUID jobId = UUID.randomUUID();
        TraceIds.run("trace-1", () -> tx.execute(status -> publisher.publish("ats.job", jobId, "JobClosed", 1, "x")));
        relay.relay();

        ConsumerRecord<String, String> record = pollOne("ats.job");
        assertThat(jsonMapper.readValue(record.value(), EventEnvelope.class).traceId()).isEqualTo("trace-1");
        assertThat(TraceIds.current()).isNull();

        var consumed = new ConsumerRecord<Object, Object>("ats.job", 0, 0, null, "x");
        record.headers().forEach(consumed.headers()::add);
        var interceptor = new TraceIdInterceptor();
        interceptor.intercept(consumed, null);
        assertThat(TraceIds.current()).isEqualTo("trace-1");
        interceptor.afterRecord(consumed, null);
        assertThat(TraceIds.current()).isNull();
    }

    @Test
    void cleanupRemovesOnlyOldSentEventsAndIds() {
        UUID unsent = insertEvent("NULL");
        UUID recent = insertEvent("now() - interval '6 days'");
        UUID old = insertEvent("now() - interval '8 days'");
        UUID seen = UUID.randomUUID();
        UUID forgotten = UUID.randomUUID();
        jdbc.sql("INSERT INTO processed_events VALUES (:a, 'X', now() - interval '29 days'), (:b, 'X', now() - interval '31 days')")
                .param("a", seen).param("b", forgotten).update();

        cleanup.cleanUp();

        assertThat(jdbc.sql("SELECT id FROM outbox_events WHERE id IN (:ids)").param("ids", List.of(unsent, recent, old))
                .query(UUID.class).list()).containsExactlyInAnyOrder(unsent, recent);
        assertThat(jdbc.sql("SELECT event_id FROM processed_events WHERE event_id IN (:ids)")
                .param("ids", List.of(seen, forgotten)).query(UUID.class).list()).containsExactly(seen);
        jdbc.sql("DELETE FROM outbox_events WHERE id = :id").param("id", unsent).update();
    }

    @Test
    void reportsTheAgeOfTheOldestUnsentEvent() {
        var registry = new SimpleMeterRegistry();
        outboxAgeMetric.bindTo(registry);
        assertThat(registry.get("talentlens.outbox.oldest.unsent").gauge().value()).isZero();

        UUID waiting = insertEvent("NULL");
        jdbc.sql("UPDATE outbox_events SET created_at = now() - interval '1 minute' WHERE id = :id")
                .param("id", waiting).update();
        assertThat(registry.get("talentlens.outbox.oldest.unsent").gauge().value()).isBetween(60.0, 90.0);
        jdbc.sql("DELETE FROM outbox_events WHERE id = :id").param("id", waiting).update();
    }

    private UUID insertEvent(String publishedAt) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, event_version, payload,
                                                   published_at)
                        VALUES (:id, 'ats.job', :id, 'X', 1, '{}', %s)
                        """.formatted(publishedAt)).param("id", id).update();
        return id;
    }

    @Test
    void rolledBackTransactionLeavesNoEvent() {
        UUID applicationId = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            publisher.publish(new ApplicationSubmitted(applicationId, "job-2"));
            status.setRollbackOnly();
        });

        Long count = jdbc.sql("SELECT count(*) FROM outbox_events WHERE aggregate_id = :id")
                .param("id", applicationId).query(Long.class).single();
        assertThat(count).isZero();
    }

    @Test
    void eventsOfOneTransactionKeepTheirOrder() {
        tx.executeWithoutResult(status -> {
            List<UUID> written = IntStream.range(0, 50).mapToObj(i -> publisher.publish(
                    new ApplicationSubmitted(UUID.randomUUID(), "job-" + i))).toList();

            assertThat(jdbc.sql("SELECT id FROM outbox_events WHERE published_at IS NULL ORDER BY created_at, id")
                    .query(UUID.class).list()).containsExactlyElementsOf(written);
            status.setRollbackOnly();
        });
    }

    @Test
    void publishingOutsideATransactionIsRejected() {
        assertThatThrownBy(() -> publisher.publish(new ApplicationSubmitted(UUID.randomUUID(), "job-3")))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void processedEventsDetectsDuplicates() {
        UUID eventId = UUID.randomUUID();

        Boolean first = tx.execute(status -> processedEvents.markProcessed(eventId, "ApplicationSubmitted"));
        Boolean duplicate = tx.execute(status -> processedEvents.markProcessed(eventId, "ApplicationSubmitted"));

        assertThat(first).isTrue();
        assertThat(duplicate).isFalse();
    }

    private ConsumerRecord<String, String> pollOne(String topic) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, String.join(",", kafkaConnection.getBootstrapServers()),
                ConsumerConfig.GROUP_ID_CONFIG, "outbox-it-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> records = new ArrayList<>();
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (records.isEmpty() && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(500)).forEach(records::add);
            }
            assertThat(records).hasSize(1);
            return records.getFirst();
        }
    }

    record ApplicationSubmitted(UUID applicationId, String jobId) implements DomainEvent {

        @Override
        public String topic() {
            return "ats.application";
        }

        @Override
        public UUID aggregateId() {
            return applicationId;
        }
    }

    // No component scan: scanning this package would register OutboxAutoConfiguration's nested
    // configuration as a regular bean, evaluating its conditions before Kafka and JDBC are configured.
    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApplication {
    }
}
