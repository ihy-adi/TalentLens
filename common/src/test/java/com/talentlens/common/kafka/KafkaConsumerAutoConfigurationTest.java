package com.talentlens.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLTransientConnectionException;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.CannotCreateTransactionException;

class KafkaConsumerAutoConfigurationTest {

    @Test
    void onlyDatabaseOutagesAreRetriedForever() {
        var outage = new CannotCreateTransactionException("no connection", new SQLTransientConnectionException());

        assertThat(KafkaConsumerAutoConfiguration.isDatabaseOutage(new RuntimeException("listener", outage))).isTrue();
        assertThat(KafkaConsumerAutoConfiguration.isDatabaseOutage(new DataIntegrityViolationException("bad"))).isFalse();
        assertThat(KafkaConsumerAutoConfiguration.isDatabaseOutage(new IllegalStateException())).isFalse();
    }
}
