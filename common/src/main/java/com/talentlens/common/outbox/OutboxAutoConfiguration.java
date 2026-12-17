package com.talentlens.common.outbox;

import javax.sql.DataSource;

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
    }
}
