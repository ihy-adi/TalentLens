package com.talentlens.common.outbox;

import javax.sql.DataSource;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Registers the outbox writer and consumer de-duplication for any service with a database, and the
 * relay for services that also have Kafka. The tables come from the shared Flyway migration in
 * {@code classpath:db/migration/common}.
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
        "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration"})
@ConditionalOnClass(JdbcClient.class)
@ConditionalOnSingleCandidate(DataSource.class)
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OutboxPublisher outboxPublisher(DataSource dataSource, JsonMapper jsonMapper) {
        return new OutboxPublisher(dataSource, jsonMapper);
    }

    @Bean
    @ConditionalOnMissingBean
    public ProcessedEvents processedEvents(DataSource dataSource) {
        return new ProcessedEvents(dataSource);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterBinder.class)
    static class MetricsConfiguration {

        /** The one to alert on: a growing value means that events are not getting out. */
        @Bean
        MeterBinder outboxAgeMetric(DataSource dataSource) {
            JdbcClient jdbc = JdbcClient.create(dataSource);
            return registry -> Gauge.builder("talentlens.outbox.oldest.unsent", () -> jdbc.sql("""
                            SELECT coalesce(extract(epoch FROM now() - min(created_at)), 0) FROM outbox_events
                            WHERE published_at IS NULL
                            """).query(Double.class).single())
                    .baseUnit("seconds").description("Age of the oldest event that was not sent yet").register(registry);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(KafkaTemplate.class)
    @ConditionalOnBean({KafkaTemplate.class, PlatformTransactionManager.class})
    @ConditionalOnProperty(prefix = "talentlens.outbox", name = "relay-enabled", matchIfMissing = true)
    @EnableScheduling
    static class RelayConfiguration {

        @Bean
        @ConditionalOnMissingBean
        OutboxRelay outboxRelay(DataSource dataSource, PlatformTransactionManager transactionManager,
                                KafkaOperations<String, String> kafka, JsonMapper jsonMapper,
                                OutboxProperties properties) {
            return new OutboxRelay(dataSource, transactionManager, kafka, jsonMapper, properties);
        }

        @Bean
        @ConditionalOnMissingBean
        OutboxCleanup outboxCleanup(DataSource dataSource, OutboxProperties properties) {
            return new OutboxCleanup(dataSource, properties);
        }
    }
}
