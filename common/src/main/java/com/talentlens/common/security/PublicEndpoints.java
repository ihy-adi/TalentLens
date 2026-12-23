package com.talentlens.common.security;

/**
 * Declare a bean of this type to let the shared security chain accept POST requests to these paths
 * without a token. The endpoints must then check the caller themselves.
 */
public record PublicEndpoints(String... postPaths) {
}
