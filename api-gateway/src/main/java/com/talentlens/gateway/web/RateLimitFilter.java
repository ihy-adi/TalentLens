package com.talentlens.gateway.web;

import java.net.InetSocketAddress;
import java.security.Principal;
import java.time.Duration;

import com.talentlens.gateway.config.GatewayProperties;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/** Runs after Spring Security, so that a caller is a verified user and not whatever a token claims. */
@Component
@Order(0)
public class RateLimitFilter implements WebFilter {

    private final TokenBuckets buckets;
    private final ProblemWriter problems;

    public RateLimitFilter(GatewayProperties properties, ProblemWriter problems) {
        this.buckets = new TokenBuckets(properties.rateLimit().requestsPerSecond(), properties.rateLimit().burst());
        this.problems = problems;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!exchange.getRequest().getPath().value().startsWith("/api/")) {
            return chain.filter(exchange);
        }
        return exchange.getPrincipal().map(Principal::getName).map(user -> "user:" + user)
                .defaultIfEmpty(address(exchange))
                .flatMap(caller -> {
                    Duration wait = buckets.take(caller, System.nanoTime());
                    if (wait.isZero()) {
                        return chain.filter(exchange);
                    }
                    exchange.getResponse().getHeaders()
                            .set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, wait.plusMillis(999).toSeconds())));
                    return problems.write(exchange, HttpStatus.TOO_MANY_REQUESTS, "too-many-requests",
                            "You are sending requests too quickly. Wait a moment and try again.");
                });
    }

    private static String address(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        return "address:" + (remote == null || remote.getAddress() == null ? "unknown"
                : remote.getAddress().getHostAddress());
    }
}
