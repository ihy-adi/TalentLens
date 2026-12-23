package com.talentlens.evaluation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * Replaces Keycloak's signature check with readable tokens of the form {@code ROLE.uuid}, so tests
 * still go through the real filter chain, role conversion and method security.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestTokens {

    public static String token(String role, UUID userId) {
        return role + "." + userId;
    }

    @Bean
    JwtDecoder testJwtDecoder() {
        return token -> {
            String[] parts = token.split("\\.");
            if (parts.length != 2) {
                throw new BadJwtException("Not a test token");
            }
            return Jwt.withTokenValue(token)
                    .header("alg", "none")
                    .subject(parts[1])
                    .claim("name", "Test " + parts[0])
                    .claim("email", parts[1] + "@example.com")
                    .claim("realm_access", Map.of("roles", List.of(parts[0])))
                    .issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(300))
                    .build();
        };
    }
}
