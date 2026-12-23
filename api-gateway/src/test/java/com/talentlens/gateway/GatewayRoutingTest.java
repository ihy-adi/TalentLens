package com.talentlens.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One small HTTP server plays ATS, matching and evaluation; nothing listens where resume-service should be. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "talentlens.gateway.rate-limit.requests-per-second=0.01", "talentlens.gateway.rate-limit.burst=5",
        "talentlens.gateway.allowed-origins=https://app.example.com",
        "talentlens.services.resume=http://localhost:1"})
@AutoConfigureTracing
@Import(GatewayRoutingTest.Tokens.class)
class GatewayRoutingTest {

    private static final Map<String, Answer> ANSWERS = new ConcurrentHashMap<>();
    private static final Map<String, String> TRACES = new ConcurrentHashMap<>();
    private static final HttpServer SERVICES = start();

    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID application = UUID.randomUUID();
    /** The rate limit counts per user, so every test gets its own. */
    private final String token = UUID.randomUUID().toString();

    @LocalServerPort
    int port;
    @Autowired
    JsonMapper json;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        for (String service : List.of("ats", "matching", "evaluation")) {
            registry.add("talentlens.services." + service, () -> "http://localhost:" + SERVICES.getAddress().getPort());
        }
    }

    @AfterAll
    static void stop() {
        SERVICES.stop(0);
    }

    @BeforeEach
    void answers() {
        ANSWERS.put("/api/v1/applications/" + application, new Answer(200, "{\"stage\":\"INTERVIEW\"}"));
        ANSWERS.put("/api/v1/applications/" + application + "/history", new Answer(200, "[{\"toStage\":\"APPLIED\"}]"));
        ANSWERS.put("/api/v1/matching/applications/" + application + "/score", new Answer(200, "{\"totalScore\":84.3}"));
        ANSWERS.put("/api/v1/evaluation/applications/" + application + "/summary",
                new Answer(200, "{\"weightedAverage\":3.2}"));
    }

    @Test
    void forwardsRequestsWithTheTraceId() throws Exception {
        String path = "/api/v1/applications/" + application;
        assertThat(get(path).body()).contains("INTERVIEW");
        assertThat(TRACES.get(path)).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
    }

    @Test
    void decisionViewCombinesTheServices() throws Exception {
        JsonNode view = body(get("/api/v1/applications/" + application + "/decision-view"));

        assertThat(view.get("application").get("stage").asString()).isEqualTo("INTERVIEW");
        assertThat(view.get("history")).hasSize(1);
        assertThat(view.get("matchScore").get("totalScore").asDouble()).isEqualTo(84.3);
        assertThat(view.get("evaluation").get("weightedAverage").asDouble()).isEqualTo(3.2);
        assertThat(view.get("unavailable")).isEmpty();
    }

    @Test
    void decisionViewNamesWhatIsMissing() throws Exception {
        ANSWERS.put("/api/v1/matching/applications/" + application + "/score", new Answer(500, "{}"));
        ANSWERS.put("/api/v1/evaluation/applications/" + application + "/summary", new Answer(404, "{}"));

        JsonNode view = body(get("/api/v1/applications/" + application + "/decision-view"));

        assertThat(view.get("application").isNull()).isFalse();
        assertThat(view.get("matchScore").isNull()).isTrue();
        assertThat(view.get("evaluation").isNull()).isTrue();
        assertThat(view.get("unavailable").toString()).isEqualTo("[\"matching-service\"]");
    }

    @Test
    void decisionViewPassesOnARefusalOfTheAts() throws Exception {
        ANSWERS.put("/api/v1/applications/" + application, new Answer(404, "{\"title\":\"Application not found\"}"));

        HttpResponse<String> response = get("/api/v1/applications/" + application + "/decision-view");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(body(response).get("title").asString()).isEqualTo("Application not found");
    }

    @Test
    void anUnreachableServiceAnswers503InTheUsualFormat() throws Exception {
        HttpResponse<String> response = get("/api/v1/resumes/" + UUID.randomUUID());

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(body(response).get("type").asString()).endsWith("/service-unavailable");
        assertThat(body(response).get("traceId").asString()).matches("[0-9a-f]{32}");
    }

    @Test
    void missingTokensAndUnknownPathsGetProblemDetails() throws Exception {
        HttpResponse<String> unauthorized = send(request("/api/v1/jobs"));
        assertThat(unauthorized.statusCode()).isEqualTo(401);
        assertThat(unauthorized.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(body(unauthorized).get("type").asString()).endsWith("/unauthorized");

        assertThat(body(get("/api/v1/nothing")).get("type").asString()).endsWith("/not-found");
    }

    @Test
    void tooManyRequestsGet429PerUser() throws Exception {
        String path = "/api/v1/applications/" + application;
        for (int i = 0; i < 5; i++) {
            assertThat(get(path).statusCode()).isEqualTo(200);
        }
        HttpResponse<String> limited = get(path);
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(Integer.parseInt(limited.headers().firstValue("Retry-After").orElseThrow())).isBetween(90, 101);
        assertThat(body(limited).get("type").asString()).endsWith("/too-many-requests");

        assertThat(send(request(path).header("Authorization", "Bearer " + UUID.randomUUID())).statusCode())
                .isEqualTo(200);
        assertThat(send(request("/actuator/health")).statusCode()).isEqualTo(200);
    }

    @Test
    void candidatesReachThePrivacyEndpointsWithoutALogin() throws Exception {
        ANSWERS.put("/api/v1/privacy/data", new Answer(200, "{\"firstName\":\"Asha\"}"));
        assertThat(send(request("/api/v1/privacy/data").POST(HttpRequest.BodyPublishers.ofString("{}"))).body())
                .contains("Asha");
        assertThat(send(request("/api/v1/privacy/data")).statusCode()).isEqualTo(401);
    }

    @Test
    void onlyConfiguredWebPagesMayCallTheApi() throws Exception {
        assertThat(preflight("https://app.example.com").headers().firstValue("Access-Control-Allow-Origin"))
                .contains("https://app.example.com");
        assertThat(preflight("https://evil.example.com").statusCode()).isEqualTo(403);
    }

    private HttpResponse<String> preflight(String origin) throws Exception {
        return send(request("/api/v1/jobs").method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", origin).header("Access-Control-Request-Method", "GET"));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send(request(path).header("Authorization", "Bearer " + token));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode body(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String trace = exchange.getRequestHeaders().getFirst("traceparent");
                if (trace != null) {
                    TRACES.put(path, trace);
                }
                Answer answer = ANSWERS.getOrDefault(path, new Answer(404, "{}"));
                byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(answer.status(), body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private record Answer(int status, String body) {
    }

    /** Accepts any token and uses it as the user's ID. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Tokens {

        @Bean
        ReactiveJwtDecoder testJwtDecoder() {
            return token -> Mono.just(Jwt.withTokenValue(token).header("alg", "none").subject(token)
                    .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build());
        }
    }
}
