package com.talentlens.gateway.web;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.talentlens.common.error.ProblemTypes;
import com.talentlens.common.tracing.TraceIds;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/** Answers with the same error format as the services. */
@Component
public class ProblemWriter {

    private final JsonMapper json;

    public ProblemWriter(JsonMapper json) {
        this.json = json;
    }

    public Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String slug, String detail) {
        return Mono.defer(() -> {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("type", ProblemTypes.of(slug).toString());
            body.put("title", status.getReasonPhrase());
            body.put("status", status.value());
            body.put("detail", detail);
            body.put("instance", exchange.getRequest().getURI().getRawPath());
            body.put("traceId", TraceIds.current());
            body.put("errors", List.of());
            ServerHttpResponse response = exchange.getResponse();
            response.setStatusCode(status);
            response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
            DataBuffer buffer = response.bufferFactory().wrap(json.writeValueAsBytes(body));
            return response.writeWith(Mono.just(buffer));
        });
    }
}
