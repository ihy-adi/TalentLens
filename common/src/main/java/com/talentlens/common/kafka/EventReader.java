package com.talentlens.common.kafka;

import com.talentlens.common.events.EventEnvelope;
import tools.jackson.databind.json.JsonMapper;

/** Reads event messages. Unparseable ones throw a Jackson exception and go straight to the dead-letter topic. */
public class EventReader {

    private final JsonMapper jsonMapper;

    public EventReader(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public EventEnvelope read(String message) {
        return jsonMapper.readValue(message, EventEnvelope.class);
    }

    /** Binds the payload to a consumer-side record; fields the record does not declare are ignored. */
    public <T> T payload(EventEnvelope event, Class<T> type) {
        return jsonMapper.treeToValue(event.payload(), type);
    }
}
