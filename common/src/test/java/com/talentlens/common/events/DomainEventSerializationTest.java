package com.talentlens.common.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DomainEventSerializationTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Test
    void payloadContainsOnlyRecordComponentsNotRoutingMetadata() {
        UUID jobId = UUID.randomUUID();

        JsonNode json = jsonMapper.readTree(jsonMapper.writeValueAsString(new JobClosed(jobId, "Backend Engineer")));

        assertThat(json.propertyNames()).containsExactlyInAnyOrder("jobId", "title");
    }

    @Test
    void eventTypeDefaultsToRecordName() {
        assertThat(new JobClosed(UUID.randomUUID(), "x").eventType()).isEqualTo("JobClosed");
    }

    record JobClosed(UUID jobId, String title) implements DomainEvent {

        @Override
        public String topic() {
            return Topics.ATS_JOB;
        }

        @Override
        public UUID aggregateId() {
            return jobId;
        }
    }
}
