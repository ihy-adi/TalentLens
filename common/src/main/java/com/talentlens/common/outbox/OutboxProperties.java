package com.talentlens.common.outbox;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param relayEnabled turn the relay off in services or tests that only write events
 * @param batchSize    maximum rows published per relay run
 * @param sendTimeout  how long to wait for a Kafka acknowledgement before retrying on the next run
 * @param keepSent      how long sent events stay in the table
 * @param keepProcessed how long processed event IDs are remembered; longer than Kafka keeps messages
 */
@ConfigurationProperties("talentlens.outbox")
public record OutboxProperties(Boolean relayEnabled, Integer batchSize, Duration sendTimeout, Duration keepSent,
                               Duration keepProcessed) {

    public OutboxProperties {
        relayEnabled = relayEnabled == null || relayEnabled;
        batchSize = batchSize == null ? 100 : batchSize;
        sendTimeout = sendTimeout == null ? Duration.ofSeconds(10) : sendTimeout;
        keepSent = keepSent == null ? Duration.ofDays(7) : keepSent;
        keepProcessed = keepProcessed == null ? Duration.ofDays(30) : keepProcessed;
    }
}
