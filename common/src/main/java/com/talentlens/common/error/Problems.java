package com.talentlens.common.error;

import java.net.URI;
import java.util.List;

import org.slf4j.MDC;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/**
 * Builds problem details in the shape documented in the API design: standard RFC 9457 fields
 * plus {@code traceId} and an {@code errors} list (empty unless there are field errors).
 */
public final class Problems {

    public static final String TRACE_ID_MDC_KEY = "traceId";

    private Problems() {
    }

    public static ProblemDetail create(HttpStatusCode status, URI type, String title, String detail, String instance) {
        return create(status, type, title, detail, instance, List.of());
    }

    public static ProblemDetail create(HttpStatusCode status, URI type, String title, String detail, String instance,
                                       List<FieldError> errors) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(type);
        problem.setTitle(title);
        setInstance(problem, instance);
        enrich(problem, errors);
        return problem;
    }

    public static void setInstance(ProblemDetail problem, String requestUri) {
        if (requestUri == null) {
            return;
        }
        try {
            problem.setInstance(URI.create(requestUri));
        } catch (IllegalArgumentException ignored) {
            // A request path that is not a valid URI is left out rather than failing the error response.
        }
    }

    public static void enrich(ProblemDetail problem, List<FieldError> errors) {
        problem.setProperty("traceId", MDC.get(TRACE_ID_MDC_KEY));
        problem.setProperty("errors", errors);
    }

    public record FieldError(String field, String message) {
    }
}
