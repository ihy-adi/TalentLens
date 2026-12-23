package com.talentlens.common.tracing;

import org.slf4j.MDC;

/**
 * The ID that connects everything one request caused. Micrometer sets it for HTTP requests. Kafka
 * listeners take it from the message, and background jobs from the row they work on, so logs and
 * events far from the original request still carry it.
 */
public final class TraceIds {

    public static final String KEY = "traceId";

    private TraceIds() {
    }

    /** @return the current trace ID, or {@code null} outside a traced request, event or job */
    public static String current() {
        return MDC.get(KEY);
    }

    /** Runs the work under the given ID; without one, the work simply runs. */
    public static void run(String traceId, Runnable work) {
        if (traceId == null) {
            work.run();
            return;
        }
        String previous = MDC.get(KEY);
        MDC.put(KEY, traceId);
        try {
            work.run();
        } finally {
            if (previous == null) {
                MDC.remove(KEY);
            } else {
                MDC.put(KEY, previous);
            }
        }
    }
}
