package com.talentlens.common.security;

/**
 * Keycloak realm roles. Spring authorities carry the {@code ROLE_} prefix, so use
 * {@code @PreAuthorize("hasRole('RECRUITER')")} or {@code hasAnyRole(...)} with these names.
 */
public final class Roles {

    public static final String ADMIN = "ADMIN";
    public static final String RECRUITER = "RECRUITER";
    public static final String HIRING_MANAGER = "HIRING_MANAGER";
    public static final String INTERVIEWER = "INTERVIEWER";

    private Roles() {
    }
}
