package com.talentlens.gateway.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** @param allowedOrigins web pages that may call the API from a browser */
@ConfigurationProperties("talentlens.gateway")
public record GatewayProperties(RateLimit rateLimit, List<String> allowedOrigins) {

    /** @param burst how many requests may come at once before the steady rate applies */
    public record RateLimit(double requestsPerSecond, int burst) {

        public RateLimit {
            if (requestsPerSecond <= 0 || burst < 1) {
                throw new IllegalArgumentException("The rate limit must allow at least one request");
            }
        }
    }
}
