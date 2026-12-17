package com.talentlens.common.events;

import java.util.UUID;

/**
 * Implemented by event payload records. The record's components become the envelope payload;
 * these methods supply the routing metadata and are not serialized.
 */
public interface DomainEvent {

    /** Topic the event is published to; one of {@link Topics}. */
    String topic();

    UUID aggregateId();

    default String eventType() {
        return getClass().getSimpleName();
    }

    default int eventVersion() {
        return 1;
    }
}
