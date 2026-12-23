package com.talentlens.gateway.web;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;

/** Ahead of Spring Boot's handler: a service that is down answers 503 in the usual error format, not a bare 500. */
@Component
@Order(-2)
public class GatewayErrorHandler implements WebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorHandler.class);

    private final ProblemWriter problems;

    public GatewayErrorHandler(ProblemWriter problems) {
        this.problems = problems;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(ex);
        }
        if (hasCause(ex, ConnectException.class) || hasCause(ex, UnknownHostException.class)) {
            log.warn("Service unreachable for {}: {}", exchange.getRequest().getPath(), ex.toString());
            return problems.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, "service-unavailable",
                    "The service behind this address is not reachable. Try again later.");
        }
        if (hasCause(ex, TimeoutException.class)) {
            return problems.write(exchange, HttpStatus.GATEWAY_TIMEOUT, "service-timeout",
                    "The service took too long to answer.");
        }
        if (ex instanceof ErrorResponse error) {
            HttpStatus status = HttpStatus.resolve(error.getStatusCode().value());
            if (status == HttpStatus.GATEWAY_TIMEOUT) {
                return problems.write(exchange, status, "service-timeout", "The service took too long to answer.");
            }
            if (status != null && status.is4xxClientError()) {
                return problems.write(exchange, status, status == HttpStatus.NOT_FOUND ? "not-found" : "malformed-request",
                        status == HttpStatus.NOT_FOUND ? "There is nothing at this address."
                                : "The request cannot be processed.");
            }
        }
        log.error("Unhandled gateway error for {}", exchange.getRequest().getPath(), ex);
        return problems.write(exchange, HttpStatus.INTERNAL_SERVER_ERROR, "internal-error",
                "An unexpected error occurred.");
    }

    private static boolean hasCause(Throwable ex, Class<? extends Throwable> type) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }
}
