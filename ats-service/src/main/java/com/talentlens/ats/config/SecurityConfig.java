package com.talentlens.ats.config;

import com.talentlens.common.security.PublicEndpoints;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    /** Candidates have no account. These endpoints check the token of a privacy link instead. */
    @Bean
    PublicEndpoints privacyEndpoints() {
        return new PublicEndpoints("/api/v1/privacy/data", "/api/v1/privacy/erase");
    }
}
