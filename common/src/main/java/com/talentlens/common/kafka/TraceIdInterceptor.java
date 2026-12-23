package com.talentlens.common.kafka;

import java.nio.charset.StandardCharsets;

import com.talentlens.common.outbox.OutboxRelay;
import com.talentlens.common.tracing.TraceIds;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.MDC;
import org.springframework.kafka.listener.RecordInterceptor;

/** Handles each message under the trace ID of the request that caused it. */
public class TraceIdInterceptor implements RecordInterceptor<Object, Object> {

    @Override
    public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record,
                                                    Consumer<Object, Object> consumer) {
        Header header = record.headers().lastHeader(OutboxRelay.TRACE_ID_HEADER);
        if (header != null) {
            MDC.put(TraceIds.KEY, new String(header.value(), StandardCharsets.UTF_8));
        }
        return record;
    }

    @Override
    public void afterRecord(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
        MDC.remove(TraceIds.KEY);
    }
}
