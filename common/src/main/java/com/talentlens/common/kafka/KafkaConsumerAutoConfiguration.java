package com.talentlens.common.kafka;

import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;

import com.talentlens.common.events.Topics;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumer defaults: a message that fails is retried three times with growing pauses and then moved to
 * {@code <topic>.DLT}, so one bad message cannot block its partition. When the database is the problem,
 * every message would fail, so the consumer waits for it instead of dead-lettering good messages. Spring Boot applies the
 * {@link CommonErrorHandler} bean to every {@code @KafkaListener}.
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration"})
@ConditionalOnClass({KafkaTemplate.class, JsonMapper.class, TransientDataAccessException.class})
@ConditionalOnBean(KafkaTemplate.class)
public class KafkaConsumerAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(KafkaConsumerAutoConfiguration.class);
    private static final int RETRIES = 3;
    private static final long OUTAGE_PAUSE_MS = 5_000;

    @Bean
    @ConditionalOnMissingBean
    public EventReader eventReader(JsonMapper jsonMapper) {
        return new EventReader(jsonMapper);
    }

    @Bean
    @ConditionalOnMissingBean(CommonErrorHandler.class)
    public DefaultErrorHandler kafkaErrorHandler(KafkaOperations<?, ?> kafka, ObjectProvider<MeterRegistry> metrics) {
        DeadLetterPublishingRecoverer publisher = new DeadLetterPublishingRecoverer(kafka,
                (record, ex) -> new TopicPartition(Topics.deadLetter(record.topic()), record.partition()));
        ConsumerRecordRecoverer deadLetters = (record, ex) -> {
            publisher.accept(record, ex);
            // Somebody has to look at these: fix the cause, then run infra/kafka/replay-dead-letters.sh.
            log.error("Moved a message to {}: partition {}, offset {}", Topics.deadLetter(record.topic()),
                    record.partition(), record.offset(), ex);
            metrics.ifAvailable(registry -> registry.counter("talentlens.events.dead.lettered", "topic", record.topic())
                    .increment());
        };
        ExponentialBackOff backOff = new ExponentialBackOff(500, 4);
        backOff.setMaxAttempts(RETRIES);
        DefaultErrorHandler handler = new DefaultErrorHandler(deadLetters, backOff);
        handler.addNotRetryableExceptions(JacksonException.class);
        handler.setBackOffFunction((record, ex) ->
                isDatabaseOutage(ex) ? new FixedBackOff(OUTAGE_PAUSE_MS, FixedBackOff.UNLIMITED_ATTEMPTS) : null);
        return handler;
    }

    @Bean
    @ConditionalOnMissingBean(RecordInterceptor.class)
    public TraceIdInterceptor traceIdInterceptor() {
        return new TraceIdInterceptor();
    }

    static boolean isDatabaseOutage(Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransientDataAccessException || cause instanceof RecoverableDataAccessException
                    || cause instanceof DataAccessResourceFailureException
                    || cause instanceof CannotCreateTransactionException
                    || cause instanceof SQLTransientException || cause instanceof SQLRecoverableException) {
                return true;
            }
        }
        return false;
    }
}
