package com.talentlens.common.error;

import java.net.URI;

/**
 * Problem type URIs used in RFC 9457 responses. The slug identifies the problem; clients should
 * branch on {@code type}, not on {@code title} or {@code detail}.
 */
public final class ProblemTypes {

    public static final String BASE = "https://talentlens.dev/problems/";

    public static final URI VALIDATION = of("validation-failed");
    public static final URI MALFORMED_REQUEST = of("malformed-request");
    public static final URI UNAUTHORIZED = of("unauthorized");
    public static final URI FORBIDDEN = of("forbidden");
    public static final URI NOT_FOUND = of("not-found");
    public static final URI CONFLICT = of("conflict");
    public static final URI PRECONDITION_FAILED = of("precondition-failed");
    public static final URI BUSINESS_RULE = of("business-rule-violation");
    public static final URI INTERNAL = of("internal-error");

    private ProblemTypes() {
    }

    public static URI of(String slug) {
        return URI.create(BASE + slug);
    }
}
