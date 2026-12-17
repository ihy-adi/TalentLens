package com.talentlens.common.error;

import java.net.URI;
import java.util.Map;

import org.springframework.http.HttpStatus;

/**
 * Base class for expected, client-facing failures. The global handler turns it into a problem
 * detail with the given status, type and title; {@code getMessage()} becomes {@code detail}.
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final URI type;
    private final String title;
    private final Map<String, Object> properties;

    public ApiException(HttpStatus status, URI type, String title, String detail) {
        this(status, type, title, detail, Map.of());
    }

    public ApiException(HttpStatus status, URI type, String title, String detail, Map<String, Object> properties) {
        super(detail);
        this.status = status;
        this.type = type;
        this.title = title;
        this.properties = Map.copyOf(properties);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public URI getType() {
        return type;
    }

    public String getTitle() {
        return title;
    }

    public Map<String, Object> getProperties() {
        return properties;
    }

    public static ApiException notFound(String resource, Object id) {
        return new ApiException(HttpStatus.NOT_FOUND, ProblemTypes.NOT_FOUND, resource + " not found",
                resource + " " + id + " does not exist or is not visible to you.");
    }

    public static ApiException conflict(String title, String detail) {
        return new ApiException(HttpStatus.CONFLICT, ProblemTypes.CONFLICT, title, detail);
    }

    public static ApiException businessRule(String slug, String title, String detail) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, ProblemTypes.of(slug), title, detail);
    }
}
