package com.talentlens.common.events;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * Wire format of every Kafka message. The payload stays a JSON tree so consumers can read the
 * envelope first and bind the payload to the record type that matches {@code eventType} and
 * {@code eventVersion}.
 */
public record EventEnvelope(
        UUID eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        UUID aggregateId,
        String traceId,
        JsonNode payload) {
}
