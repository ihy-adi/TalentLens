package com.talentlens.gateway.decision;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;

/**
 * Everything needed to decide about one application: its stage and history, the match score and the
 * interview summary. Each service checks the caller's token and rules itself. Only the ATS is
 * indispensable; when another service is down, its part is missing and named in {@code unavailable}.
 */
@RestController
public class DecisionViewController {

    private static final Logger log = LoggerFactory.getLogger(DecisionViewController.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final WebClient http;
    private final String ats;
    private final String matching;
    private final String evaluation;

    public DecisionViewController(WebClient.Builder http, @Value("${talentlens.services.ats}") String ats,
                                  @Value("${talentlens.services.matching}") String matching,
                                  @Value("${talentlens.services.evaluation}") String evaluation) {
        this.http = http.build();
        this.ats = ats;
        this.matching = matching;
        this.evaluation = evaluation;
    }

    @GetMapping("/api/v1/applications/{applicationId}/decision-view")
    public Mono<ResponseEntity<Object>> decisionView(@PathVariable UUID applicationId,
                                                     @RequestHeader(HttpHeaders.AUTHORIZATION) String token) {
        String application = ats + "/api/v1/applications/" + applicationId;
        return Mono.zip(get(application, token), get(application + "/history", token),
                        optional("matching-service",
                                get(matching + "/api/v1/matching/applications/" + applicationId + "/score", token)),
                        optional("evaluation-service",
                                get(evaluation + "/api/v1/evaluation/applications/" + applicationId + "/summary", token)))
                .map(parts -> {
                    List<String> unavailable = new ArrayList<>();
                    parts.getT3().unavailable().ifPresent(unavailable::add);
                    parts.getT4().unavailable().ifPresent(unavailable::add);
                    return ResponseEntity.ok().<Object>body(new DecisionView(parts.getT1(), parts.getT2(),
                            parts.getT3().body(), parts.getT4().body(), unavailable));
                })
                // The ATS refused or failed: pass its answer on.
                .onErrorResume(WebClientResponseException.class, ex -> Mono.just(ResponseEntity.status(ex.getStatusCode())
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(ex.getResponseBodyAsByteArray())));
    }

    private Mono<JsonNode> get(String url, String token) {
        return http.get().uri(url).header(HttpHeaders.AUTHORIZATION, token).retrieve().bodyToMono(JsonNode.class)
                .timeout(TIMEOUT);
    }

    /** 404 is normal shortly after applying: the service has not heard of the application yet. */
    private static Mono<Part> optional(String service, Mono<JsonNode> body) {
        return body.map(found -> new Part(found, Optional.empty()))
                .onErrorResume(ex -> {
                    if (ex instanceof WebClientResponseException answer && isNotFound(answer.getStatusCode())) {
                        return Mono.just(new Part(null, Optional.empty()));
                    }
                    log.warn("Decision view without {}: {}", service, ex.toString());
                    return Mono.just(new Part(null, Optional.of(service)));
                });
    }

    private static boolean isNotFound(HttpStatusCode status) {
        return status.value() == 404;
    }

    /** @param unavailable services that did not answer; their part is {@code null} */
    public record DecisionView(JsonNode application, JsonNode history, JsonNode matchScore, JsonNode evaluation,
                               List<String> unavailable) {
    }

    private record Part(JsonNode body, Optional<String> unavailable) {
    }
}
