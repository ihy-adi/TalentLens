package com.talentlens.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import com.talentlens.common.events.EventEnvelope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Jobs and applications arrive through Kafka; everything else goes over HTTP, against real Postgres. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestTokens.class})
class EvaluationApiIT {

    private static final String RECRUITER = TestTokens.token("RECRUITER", UUID.randomUUID());

    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID managerId = UUID.randomUUID();
    private final String manager = TestTokens.token("HIRING_MANAGER", managerId);
    private final UUID candidate = UUID.randomUUID();
    private final UUID job = UUID.randomUUID();

    @LocalServerPort
    int port;
    @Autowired
    JsonMapper json;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    KafkaTemplate<String, String> kafka;

    /** The plan's "done when" for this phase. */
    @Test
    void threeInterviewersSubmitAndTheHiringManagerSeesTheSummary() throws Exception {
        UUID application = applicationWithTemplate();
        List<Interviewer> panel = List.of(schedule(application), schedule(application), schedule(application));
        assertThat(summary(application).get("pendingCount").asInt()).isEqualTo(3);
        assertThat(summary(application).get("weightedAverage").isNull()).isTrue();

        submit(panel.get(0), 4, 3, "STRONG_YES");
        submit(panel.get(1), 3, 2, "NO");
        submit(panel.get(2), 4, 2, "YES");

        JsonNode summary = summary(application);
        assertThat(summary.get("submittedCount").asInt()).isEqualTo(3);
        assertThat(summary.get("pendingCount").asInt()).isZero();
        assertThat(summary.get("weightedAverage").asDouble()).isEqualTo(3.13);
        assertThat(summary.get("competencyAverages").get("Code quality").asDouble()).isEqualTo(3.67);
        assertThat(summary.get("recommendationCounts").get("STRONG_NO").asInt()).isZero();
        assertThat(summary.get("highDisagreement").asBoolean()).isFalse();
        assertThat(call(manager, "GET", "/applications/" + application + "/scorecards", null).body()).hasSize(3);

        List<JsonNode> events = outbox(application);
        assertThat(events).extracting(e -> e.get("type").asString()).containsExactly(
                "ScorecardSubmitted", "EvaluationSummaryUpdated", "ScorecardSubmitted", "EvaluationSummaryUpdated",
                "ScorecardSubmitted", "EvaluationSummaryUpdated");
        assertThat(events.getLast().get("payload").get("weightedAverage").asDouble()).isEqualTo(3.13);
        assertThat(events.toString()).doesNotContain("evidence");
    }

    @Test
    void interviewersReadOthersOnlyAfterSubmittingAllOfTheirOwn() throws Exception {
        UUID application = applicationWithTemplate();
        Interviewer first = schedule(application);
        Interviewer second = schedule(application);
        UUID secondInterview = interview(second.id(), application);
        String path = "/applications/" + application + "/scorecards";
        submit(first, 1, 1, "STRONG_NO");

        assertThat(call(second.token(), "GET", path, null).problem()).isEqualTo("blind-feedback");
        assertThat(call(second.token(), "GET", "/scorecards/" + first.scorecard(), null).status()).isEqualTo(403);
        submit(second, 4, 4, "STRONG_YES");
        // The second interview is still open.
        assertThat(call(second.token(), "GET", path, null).status()).isEqualTo(403);
        call(RECRUITER, "PATCH", "/interviews/" + secondInterview, Map.of("status", "CANCELLED"));

        assertThat(call(second.token(), "GET", path, null).body()).hasSize(2);
        assertThat(call(second.token(), "GET", "/scorecards/" + first.scorecard(), null).status()).isEqualTo(200);
        // Somebody who does not interview this candidate learns nothing, not even that the application exists.
        String stranger = TestTokens.token("INTERVIEWER", UUID.randomUUID());
        assertThat(call(stranger, "GET", path, null).status()).isEqualTo(404);
        assertThat(call(stranger, "GET", "/scorecards/" + first.scorecard(), null).status()).isEqualTo(404);
        assertThat(summary(application).get("highDisagreement").asBoolean()).isTrue();
    }

    @Test
    void draftsAreIncompletePrivateAndProtectedAgainstLostUpdates() throws Exception {
        UUID application = applicationWithTemplate();
        Interviewer interviewer = schedule(application);
        String path = "/scorecards/" + interviewer.scorecard();
        List<String> competencies = competencies(interviewer);

        Response draft = call(interviewer.token(), "PUT", path, Map.of("ratings",
                List.of(Map.of("competencyId", competencies.getFirst(), "rating", 3))));
        assertThat(draft.status()).isEqualTo(200);
        assertThat(draft.etag()).isEqualTo("\"1\"");
        assertThat(call(interviewer.token(), "PUT", path, body(interviewer, 3, 3, "YES"), "\"0\"").status())
                .isEqualTo(412);
        Response incomplete = call(interviewer.token(), "POST", path + "/submit", null);
        assertThat(incomplete.problem()).isEqualTo("incomplete-scorecard");
        assertThat(incomplete.body().get("detail").asString())
                .contains("evidence for 'Code quality'", "a rating for 'Design'", "a recommendation");

        for (String other : List.of(RECRUITER, manager)) {
            assertThat(call(other, "GET", path, null).status()).isEqualTo(404);
            assertThat(call(other, "PUT", path, body(interviewer, 4, 4, "YES")).status()).isEqualTo(404);
            assertThat(call(other, "POST", path + "/submit", null).status()).isEqualTo(404);
        }

        submit(interviewer, 3, 3, "YES");
        assertThat(call(interviewer.token(), "PUT", path, body(interviewer, 4, 4, "YES")).problem())
                .isEqualTo("scorecard-submitted");
        assertThat(call(interviewer.token(), "POST", path + "/submit", null).problem())
                .isEqualTo("scorecard-submitted");
        assertThat(call(manager, "GET", path, null).body().get("ratings").get(0).get("evidence").asString())
                .isEqualTo("Saw it");
    }

    @Test
    void scorecardsKeepTheTemplateTheyStartedWith() throws Exception {
        UUID application = applicationWithTemplate();
        Interviewer interviewer = schedule(application);
        for (int i = 0; i < 2; i++) {
            Response saved = call(manager, "POST", "/jobs/" + job + "/scorecard-template",
                    template(Map.of("name", "Teamwork", "weight", 1)));
            assertThat(saved.status()).isEqualTo(201);
        }

        submit(interviewer, 4, 4, "YES");
        Interviewer later = schedule(application);
        assertThat(competencies(later)).hasSize(1);
        assertThat(call(RECRUITER, "GET", "/jobs/" + job + "/scorecard-template", null).body().get("version").asInt())
                .isEqualTo(3);
        // Version 2 was never used, so it is gone.
        assertThat(jdbc.sql("SELECT version FROM scorecard_template WHERE job_id = :id ORDER BY version")
                .param("id", job).query(Integer.class).list()).containsExactly(1, 3);
        assertThat(summary(application).get("weightedAverage").asDouble()).isEqualTo(4);
    }

    @Test
    void templatesAreValidated() throws Exception {
        UUID application = application();
        assertThat(call(RECRUITER, "POST", "/interviews", request(application, UUID.randomUUID())).problem())
                .isEqualTo("scorecard-template-missing");
        String path = "/jobs/" + job + "/scorecard-template";
        assertThat(call(manager, "GET", path, null).status()).isEqualTo(404);
        assertThat(call(manager, "POST", path, template(Map.of("name", "A", "weight", 0.5))).problem())
                .isEqualTo("invalid-weights");
        assertThat(call(manager, "POST", path, template(Map.of("name", "A", "weight", 0.5),
                Map.of("name", "a ", "weight", 0.5))).problem()).isEqualTo("duplicate-competency");
        assertThat(call(manager, "POST", path, template()).status()).isEqualTo(400);
        assertThat(call(manager, "POST", path, template(Map.of("name", "A", "weight", 0.3333),
                Map.of("name", "B", "weight", 0.6667))).status()).isEqualTo(400);
    }

    @Test
    void interviewsCanBeMovedAndCancelledUntilFeedbackIsGiven() throws Exception {
        UUID application = applicationWithTemplate();
        Interviewer interviewer = schedule(application);
        String path = "/interviews/" + interviewer.interview();

        Response moved = call(manager, "PATCH", path, Map.of("scheduledAt", "2030-01-02T03:04:05Z"));
        assertThat(moved.body().get("scheduledAt").asString()).isEqualTo("2030-01-02T03:04:05Z");
        assertThat(moved.body().get("status").asString()).isEqualTo("SCHEDULED");
        assertThat(call(manager, "PATCH", path, Map.of("status", "COMPLETED")).problem())
                .isEqualTo("invalid-interview-status");

        assertThat(call(manager, "PATCH", path, Map.of("status", "CANCELLED")).status()).isEqualTo(200);
        assertThat(call(manager, "PATCH", path, Map.of("status", "CANCELLED")).problem())
                .isEqualTo("interview-not-scheduled");
        assertThat(call(interviewer.token(), "PUT", "/scorecards/" + interviewer.scorecard(),
                body(interviewer, 3, 3, "YES")).problem()).isEqualTo("interview-cancelled");
        assertThat(summary(application).get("pendingCount").asInt()).isZero();
        assertThat(outbox(UUID.fromString(interviewer.interview()))).extracting(e -> e.get("type").asString())
                .containsExactly("InterviewScheduled", "InterviewCancelled");

        Interviewer done = schedule(application);
        submit(done, 3, 3, "YES");
        assertThat(call(manager, "GET", "/interviews/" + done.interview(), null).body().get("status").asString())
                .isEqualTo("COMPLETED");
        assertThat(call(manager, "PATCH", "/interviews/" + done.interview(), Map.of("status", "CANCELLED")).problem())
                .isEqualTo("interview-not-scheduled");

        awaitProcessed(send("ats.application", "ApplicationStageChanged", application, Map.of("applicationId",
                application, "jobId", job, "fromStage", "INTERVIEW", "toStage", "REJECTED", "version", 5)));
        assertThat(call(RECRUITER, "POST", "/interviews", request(application, UUID.randomUUID())).problem())
                .isEqualTo("application-not-active");
    }

    @Test
    void everyoneListsOnlyTheInterviewsTheyMaySee() throws Exception {
        UUID application = applicationWithTemplate();
        Interviewer interviewer = schedule(application);
        schedule(application);
        String otherManager = TestTokens.token("HIRING_MANAGER", UUID.randomUUID());

        assertThat(listed(interviewer.token(), "")).containsExactly(interviewer.interview());
        assertThat(listed(manager, "")).hasSize(2);
        assertThat(listed(manager, "?mine=true")).isEmpty();
        assertThat(listed(manager, "?size=1&page=1")).hasSize(1);
        assertThat(listed(RECRUITER, "?applicationId=" + application)).hasSize(2);
        assertThat(listed(otherManager, "?applicationId=" + application)).isEmpty();

        assertThat(call(otherManager, "GET", "/interviews/" + interviewer.interview(), null).status()).isEqualTo(404);
        assertThat(call(otherManager, "GET", "/applications/" + application + "/summary", null).status()).isEqualTo(404);
        assertThat(call(otherManager, "GET", "/applications/" + application + "/scorecards", null).status())
                .isEqualTo(404);
        assertThat(call(otherManager, "GET", "/jobs/" + job + "/scorecard-template", null).status()).isEqualTo(404);
        assertThat(call(otherManager, "POST", "/jobs/" + job + "/scorecard-template",
                template(Map.of("name", "A", "weight", 1))).status()).isEqualTo(404);
        assertThat(call(otherManager, "POST", "/interviews", request(application, UUID.randomUUID())).status())
                .isEqualTo(404);
        assertThat(call(otherManager, "PATCH", "/interviews/" + interviewer.interview(),
                Map.of("status", "CANCELLED")).status()).isEqualTo(404);
        assertThat(call(interviewer.token(), "GET", "/jobs/" + job + "/scorecard-template", null).status())
                .isEqualTo(200);
    }

    /** A manager can interview for somebody else's job; the blind rule then applies to them too. */
    @Test
    void managersInterviewingForAnotherJobAreTreatedAsInterviewers() throws Exception {
        UUID application = applicationWithTemplate();
        submit(schedule(application), 3, 3, "YES");
        UUID guestId = UUID.randomUUID();
        String guest = TestTokens.token("HIRING_MANAGER", guestId);
        interview(guestId, application);

        assertThat(listed(guest, "?mine=true")).hasSize(1);
        assertThat(call(guest, "GET", "/applications/" + application + "/scorecards", null).problem())
                .isEqualTo("blind-feedback");
    }

    @ParameterizedTest
    @CsvSource({"POST,  /jobs/{id}/scorecard-template", "POST,  /interviews", "PATCH, /interviews/{id}",
            "GET,   /applications/{id}/summary"})
    void interviewersCannotManage(String method, String path) {
        Object body = path.endsWith("template") ? template(Map.of("name", "A", "weight", 1))
                : path.equals("/interviews") ? request(UUID.randomUUID(), UUID.randomUUID())
                : method.equals("PATCH") ? Map.of() : null;
        assertThat(call(TestTokens.token("INTERVIEWER", UUID.randomUUID()), method,
                path.replace("{id}", UUID.randomUUID().toString()), body).status()).isEqualTo(403);
    }

    @ParameterizedTest
    @ValueSource(strings = {"?size=0", "?size=101", "?page=-1", "?applicationId=x"})
    void invalidParametersGet400(String query) {
        assertThat(call(RECRUITER, "GET", "/interviews" + query, null).status()).isEqualTo(400);
    }

    @Test
    void scorecardsSubmittedAtOnceAreAllInTheLastSummaryEvent() throws Exception {
        UUID application = applicationWithTemplate();
        List<Interviewer> panel = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Interviewer interviewer = schedule(application);
            call(interviewer.token(), "PUT", "/scorecards/" + interviewer.scorecard(),
                    body(interviewer, i % 4 + 1, i % 4 + 1, "YES"));
            panel.add(interviewer);
        }

        CompletableFuture.allOf(panel.stream().map(i -> CompletableFuture.runAsync(() -> assertThat(
                call(i.token(), "POST", "/scorecards/" + i.scorecard() + "/submit", null).status()).isEqualTo(200)))
                .toArray(CompletableFuture[]::new)).get();

        // 1, 2, 3, 4, 1, 2
        assertThat(summary(application).get("weightedAverage").asDouble()).isEqualTo(2.17);
        assertThat(outbox(application).getLast().get("payload").get("weightedAverage").asDouble()).isEqualTo(2.17);
    }

    @Test
    void eventsMayArriveInAnyOrderAndTwice() throws Exception {
        UUID application = UUID.randomUUID();
        UUID eventId = applyEvent(application);
        awaitProcessed(eventId);
        assertThat(call(manager, "GET", "/applications/" + application + "/summary", null).status()).isEqualTo(404);
        awaitProcessed(sendJob(managerId, 2));
        assertThat(call(manager, "GET", "/applications/" + application + "/summary", null).status()).isEqualTo(200);

        // An older event does not hand the job back to an earlier manager.
        awaitProcessed(sendJob(UUID.randomUUID(), 1));
        assertThat(call(manager, "GET", "/applications/" + application + "/summary", null).status()).isEqualTo(200);
        send(eventId, "ats.application", "ApplicationSubmitted", application, Map.of("garbage", true));
        awaitProcessed(sendJob(managerId, 3));
        assertThat(call(manager, "GET", "/applications/" + application + "/summary", null).status()).isEqualTo(200);
    }

    /** Happens when the application's event failed first and was replayed after the stage change. */
    @Test
    void aStageChangeArrivingBeforeItsApplicationIsKept() throws Exception {
        UUID application = UUID.randomUUID();
        awaitProcessed(sendJob(managerId, 1));
        for (int[] change : new int[][] {{3, 1}, {2, 0}}) {
            awaitProcessed(send("ats.application", "ApplicationStageChanged", application, Map.of("applicationId",
                    application, "jobId", job, "toStage", change[1] == 1 ? "REJECTED" : "SCREENING", "version", change[0])));
        }
        awaitProcessed(applyEvent(application));

        assertThat(call(manager, "POST", "/interviews", request(application, UUID.randomUUID())).problem())
                .isEqualTo("application-not-active");
        assertThat(jdbc.sql("SELECT count(*) FROM early_stage WHERE application_id = :id").param("id", application)
                .query(Long.class).single()).isZero();
    }

    @Test
    void erasingACandidateRemovesEverythingForGood() throws Exception {
        UUID application = applicationWithTemplate();
        Interviewer interviewer = schedule(application);
        submit(interviewer, 2, 2, "NO");

        awaitProcessed(send("ats.candidate", "CandidateDeleted", candidate, Map.of("candidateId", candidate)));

        assertThat(call(RECRUITER, "GET", "/applications/" + application + "/summary", null).status()).isEqualTo(404);
        assertThat(call(interviewer.token(), "GET", "/scorecards/" + interviewer.scorecard(), null).status())
                .isEqualTo(404);
        assertThat(outbox(application)).isEmpty();
        assertThat(outbox(UUID.fromString(interviewer.interview()))).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM scorecard_rating WHERE scorecard_id = :id")
                .param("id", UUID.fromString(interviewer.scorecard())).query(Long.class).single()).isZero();
        // The template belongs to the job, not to the candidate.
        assertThat(call(manager, "GET", "/jobs/" + job + "/scorecard-template", null).status()).isEqualTo(200);

        awaitProcessed(applyEvent(UUID.randomUUID()));
        assertThat(jdbc.sql("SELECT count(*) FROM application_ref WHERE candidate_id = :id").param("id", candidate)
                .query(Long.class).single()).isZero();
    }

    // --- Setup

    private UUID application() throws Exception {
        UUID application = UUID.randomUUID();
        awaitProcessed(sendJob(managerId, 1), applyEvent(application));
        return application;
    }

    private UUID applicationWithTemplate() throws Exception {
        UUID application = application();
        assertThat(call(manager, "POST", "/jobs/" + job + "/scorecard-template", template(
                Map.of("name", "Code quality", "weight", 0.6, "ratingGuide", "4: clean and tested"),
                Map.of("name", "Design", "weight", 0.4))).status()).isEqualTo(201);
        return application;
    }

    private Interviewer schedule(UUID application) {
        UUID interviewer = UUID.randomUUID();
        Response response = call(RECRUITER, "POST", "/interviews", request(application, interviewer));
        assertThat(response.status()).as(String.valueOf(response.body())).isEqualTo(201);
        return new Interviewer(interviewer, response.body().get("id").asString(),
                response.body().get("scorecardId").asString());
    }

    private UUID interview(UUID interviewer, UUID application) {
        return UUID.fromString(call(RECRUITER, "POST", "/interviews", request(application, interviewer)).body()
                .get("id").asString());
    }

    private void submit(Interviewer interviewer, int code, int design, String recommendation) {
        String path = "/scorecards/" + interviewer.scorecard();
        assertThat(call(interviewer.token(), "PUT", path, body(interviewer, code, design, recommendation)).status())
                .isEqualTo(200);
        assertThat(call(interviewer.token(), "POST", path + "/submit", null).status()).isEqualTo(200);
    }

    private Map<String, Object> body(Interviewer interviewer, int code, int design, String recommendation) {
        List<String> competencies = competencies(interviewer);
        return Map.of("recommendation", recommendation, "ratings", List.of(
                Map.of("competencyId", competencies.get(0), "rating", code, "evidence", "Saw it"),
                Map.of("competencyId", competencies.get(1), "rating", design, "evidence", "Heard it")));
    }

    private List<String> competencies(Interviewer interviewer) {
        return call(interviewer.token(), "GET", "/scorecards/" + interviewer.scorecard(), null).body()
                .get("competencies").valueStream().map(c -> c.get("id").asString()).toList();
    }

    @SafeVarargs
    private static Map<String, Object> template(Map<String, Object>... competencies) {
        return Map.of("name", "Backend", "competencies", List.of(competencies));
    }

    private static Map<String, Object> request(UUID application, UUID interviewer) {
        return Map.of("applicationId", application, "interviewerId", interviewer, "interviewType", "TECHNICAL",
                "scheduledAt", Instant.now().toString());
    }

    private UUID sendJob(UUID manager, long version) throws Exception {
        return send("ats.job", "JobUpdated", job, Map.of("jobId", job, "hiringManagerId", manager, "version", version));
    }

    private UUID applyEvent(UUID application) throws Exception {
        Map<String, Object> payload = new HashMap<>(Map.of("applicationId", application, "jobId", job,
                "candidateId", candidate, "appliedAt", Instant.now().toString(), "version", 0));
        payload.put("resumeId", null);
        return send("ats.application", "ApplicationSubmitted", application, payload);
    }

    private UUID send(String topic, String type, UUID aggregateId, Map<String, ?> payload) throws Exception {
        return send(UUID.randomUUID(), topic, type, aggregateId, payload);
    }

    private UUID send(UUID eventId, String topic, String type, UUID aggregateId, Map<String, ?> payload)
            throws Exception {
        EventEnvelope event = new EventEnvelope(eventId, type, 1, Instant.now(), aggregateId, null,
                json.valueToTree(payload));
        kafka.send(topic, aggregateId.toString(), json.writeValueAsString(event)).get();
        return eventId;
    }

    // --- Reading

    private void awaitProcessed(UUID... eventIds) {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(50)).until(() -> jdbc
                .sql("SELECT count(*) FROM processed_events WHERE event_id = ANY(:ids)").param("ids", eventIds)
                .query(Long.class).single() == eventIds.length);
    }

    private JsonNode summary(UUID application) {
        return call(manager, "GET", "/applications/" + application + "/summary", null).body();
    }

    private List<String> listed(String token, String query) {
        return call(token, "GET", "/interviews" + query, null).body().get("content").valueStream()
                .map(i -> i.get("id").asString()).toList();
    }

    /** In the order the relay sends them. */
    private List<JsonNode> outbox(UUID aggregateId) {
        return jdbc.sql("""
                        SELECT jsonb_build_object('type', event_type, 'payload', payload)::text FROM outbox_events
                        WHERE aggregate_id = :id ORDER BY created_at, id
                        """)
                .param("id", aggregateId).query(String.class).list().stream().map(json::readTree).toList();
    }

    private Response call(String token, String method, String path, Object body) {
        return call(token, method, path, body, null);
    }

    private Response call(String token, String method, String path, Object body, String ifMatch) {
        HttpRequest.Builder request = HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + "/api/v1/evaluation" + path))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(),
                    response.body().isBlank() ? null : json.readTree(response.body()),
                    response.headers().firstValue("ETag").orElse(null));
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private record Interviewer(UUID id, String interview, String scorecard) {

        String token() {
            return TestTokens.token("INTERVIEWER", id);
        }
    }

    private record Response(int status, JsonNode body, String etag) {

        String problem() {
            String type = body.get("type").asString();
            return type.substring(type.lastIndexOf('/') + 1);
        }
    }
}
