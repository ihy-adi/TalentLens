package com.talentlens.ats;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import com.talentlens.ats.application.RetentionJob;
import com.talentlens.ats.infrastructure.JobRepository;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Drives the public API over HTTP against real Postgres and Kafka. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestTokens.class})
class AtsApiIT {

    private static final String ADMIN = TestTokens.token("ADMIN", UUID.randomUUID());
    private static final String RECRUITER = TestTokens.token("RECRUITER", UUID.randomUUID());
    private static final String INTERVIEWER = TestTokens.token("INTERVIEWER", UUID.randomUUID());
    private static final UUID MANAGER_ID = UUID.randomUUID();
    private static final String MANAGER = TestTokens.token("HIRING_MANAGER", MANAGER_ID);
    private static final String OTHER_MANAGER = TestTokens.token("HIRING_MANAGER", UUID.randomUUID());

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    int port;
    @Autowired
    JsonMapper json;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    KafkaConnectionDetails kafka;
    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    JobRepository jobs;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    RetentionJob retention;

    @Test
    void recruiterTakesACandidateThroughThePipeline() {
        Response created = post(RECRUITER, "/jobs", jobBody("Pipeline job"));
        assertThat(created.status()).isEqualTo(201);
        String jobId = created.id();
        assertThat(created.header("Location")).isEqualTo("/api/v1/jobs/" + jobId);
        assertThat(created.body().get("status").asString()).isEqualTo("DRAFT");
        // "Postgres" is an alias: skills are stored under their canonical names.
        assertThat(created.body().get("skills")).extracting(s -> s.get("name").asString())
                .containsExactly("java", "postgresql", "aws");
        assertThat(post(RECRUITER, "/jobs/" + jobId + "/publish", null).body().get("status").asString())
                .isEqualTo("OPEN");

        String candidateId = createCandidate();
        Response applied = apply(jobId, candidateId);
        assertThat(applied.status()).isEqualTo(201);
        String applicationId = applied.id();

        assertThat(move(RECRUITER, applicationId, "SCREENING", null).status()).isEqualTo(200);
        assertThat(move(RECRUITER, applicationId, "INTERVIEW", "Good screen").status()).isEqualTo(200);
        assertThat(move(RECRUITER, applicationId, "OFFER", null).status()).isEqualTo(403);
        assertThat(move(MANAGER, applicationId, "OFFER", null).status()).isEqualTo(200);
        assertThat(move(MANAGER, applicationId, "HIRED", null).body().get("stage").asString()).isEqualTo("HIRED");

        JsonNode history = get(RECRUITER, "/applications/" + applicationId + "/history").body();
        assertThat(history).extracting(h -> h.get("toStage").asString())
                .containsExactly("APPLIED", "SCREENING", "INTERVIEW", "OFFER", "HIRED");
        assertThat(history.get(0).get("fromStage").isNull()).isTrue();
        assertThat(history.get(2).get("reason").asString()).isEqualTo("Good screen");
        assertThat(history.get(4).get("changedByName").asString()).isEqualTo("Test HIRING_MANAGER");

        JsonNode pipeline = get(MANAGER, "/jobs/" + jobId + "/pipeline").body();
        assertThat(pipeline.get("total").asInt()).isEqualTo(1);
        assertThat(pipeline.get("stages").get("HIRED").asInt()).isEqualTo(1);
        assertThat(pipeline.get("stages").get("APPLIED").asInt()).isZero();

        List<JsonNode> events = pollEvents("ats.application", applicationId, 5);
        assertThat(events).extracting(e -> e.get("eventType").asString()).containsExactly("ApplicationSubmitted",
                "ApplicationStageChanged", "ApplicationStageChanged", "ApplicationStageChanged",
                "ApplicationStageChanged");
        assertThat(events.get(0).get("payload").get("candidateId").asString()).isEqualTo(candidateId);
        assertThat(events.get(4).get("payload").get("toStage").asString()).isEqualTo("HIRED");
    }

    @Test
    void jobEventsAreOnlyPublishedOnceTheJobIsPublic() {
        String jobId = post(RECRUITER, "/jobs", jobBody("Events job")).id();
        put(RECRUITER, "/jobs/" + jobId, jobBody("Edited draft"), null);
        assertThat(eventTypes(jobId)).isEmpty();

        post(RECRUITER, "/jobs/" + jobId + "/publish", null);
        put(RECRUITER, "/jobs/" + jobId, jobBody("Edited open job"), null);
        post(MANAGER, "/jobs/" + jobId + "/close", null);

        assertThat(eventTypes(jobId)).containsExactly("JobPublished", "JobUpdated", "JobClosed");
        String payload = jdbc.sql("SELECT payload::text FROM outbox_events WHERE aggregate_id = :id "
                        + "AND event_type = 'JobUpdated'")
                .param("id", UUID.fromString(jobId)).query(String.class).single();
        JsonNode event = json.readTree(payload);
        assertThat(event.get("title").asString()).isEqualTo("Edited open job");
        assertThat(event.get("requiredSkills")).extracting(s -> s.get("name").asString())
                .containsExactly("java", "postgresql");
        assertThat(event.get("preferredSkills")).hasSize(1);
        assertThat(event.get("hiringManagerId").asString()).isEqualTo(MANAGER_ID.toString());
        assertThat(put(RECRUITER, "/jobs/" + jobId, jobBody("Too late"), null).problem()).isEqualTo("job-closed");
    }

    @Test
    void skillOnlyEditsBumpTheVersionAndStaleEditsAreRefused() {
        Response created = post(RECRUITER, "/jobs", jobBody("Versioned job"));
        String path = "/jobs/" + created.id();
        String firstTag = created.header("ETag");

        Map<String, Object> changedSkill = jobBody("Versioned job");
        changedSkill.put("skills", List.of(skill("Java", "REQUIRED", 1)));
        Response updated = put(RECRUITER, path, changedSkill, firstTag);
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.header("ETag")).isNotEqualTo(firstTag);
        assertThat(get(RECRUITER, path).header("ETag")).isEqualTo(updated.header("ETag"));
        assertThat(get(RECRUITER, path).body().get("skills")).hasSize(1);

        Response stale = put(RECRUITER, path, jobBody("Lost update"), firstTag);
        assertThat(stale.status()).isEqualTo(412);
        assertThat(call(RECRUITER, "POST", path + "/publish", null, firstTag).status()).isEqualTo(412);
        assertThat(get(RECRUITER, path).body().get("title").asString()).isEqualTo("Versioned job");
    }

    @Test
    void duplicateCandidateEmailLinksToTheExistingCandidate() {
        String email = UUID.randomUUID() + "@example.com";
        String id = post(RECRUITER, "/candidates", candidateBody(email)).id();

        Response duplicate = post(RECRUITER, "/candidates", candidateBody(email.toUpperCase()));

        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(duplicate.body().get("existingCandidate").asString()).isEqualTo("/api/v1/candidates/" + id);
    }

    @Test
    void simultaneousDuplicatesCreateOneCandidate() {
        String email = UUID.randomUUID() + "@example.com";

        List<CompletableFuture<Integer>> calls = IntStream.range(0, 6)
                .mapToObj(i -> CompletableFuture.supplyAsync(
                        () -> post(RECRUITER, "/candidates", candidateBody(email)).status()))
                .toList();

        assertThat(calls.stream().map(CompletableFuture::join)).containsOnlyOnce(201).containsOnly(201, 409);
    }

    @Test
    void applicationRulesAreEnforced() {
        String draft = post(RECRUITER, "/jobs", jobBody("Draft job")).id();
        String candidateId = createCandidate();
        assertThat(apply(draft, candidateId).problem()).isEqualTo("job-not-open");

        String open = openJob();
        String applicationId = apply(open, candidateId).id();
        assertThat(apply(open, candidateId).status()).isEqualTo(409);
        assertThat(apply(open, UUID.randomUUID().toString()).status()).isEqualTo(404);
        assertThat(move(RECRUITER, applicationId, "INTERVIEW", null).problem()).isEqualTo("invalid-stage-transition");
        assertThat(move(RECRUITER, applicationId, "REJECTED", null).problem()).isEqualTo("rejection-reason-required");
        assertThat(move(RECRUITER, applicationId, "REJECTED", "Role filled").body().get("rejectionReason").asString())
                .isEqualTo("Role filled");
    }

    /** Holds the shared lock an in-flight application takes and checks that closing the job waits for it. */
    @Test
    void aJobCannotCloseWhileAnApplicationIsBeingSaved() {
        String jobId = openJob();
        CompletableFuture<Response> close = tx.execute(status -> {
            jobs.findForApplying(UUID.fromString(jobId)).orElseThrow();
            CompletableFuture<Response> pending =
                    CompletableFuture.supplyAsync(() -> post(RECRUITER, "/jobs/" + jobId + "/close", null));
            assertThat(pending.copy().completeOnTimeout(null, 1, java.util.concurrent.TimeUnit.SECONDS).join())
                    .as("close must wait").isNull();
            return pending;
        });

        assertThat(close.join().status()).isEqualTo(200);
        assertThat(apply(jobId, createCandidate()).problem()).isEqualTo("job-not-open");
    }

    @Test
    void hiringManagersSeeOnlyTheirOwnJobsAndApplicants() {
        String jobId = openJob();
        String candidateId = createCandidate();
        String applicationId = apply(jobId, candidateId).id();

        for (String path : List.of("/jobs/" + jobId, "/jobs/" + jobId + "/pipeline", "/candidates/" + candidateId,
                "/applications/" + applicationId, "/applications/" + applicationId + "/history",
                "/applications/" + applicationId + "/notes")) {
            assertThat(get(MANAGER, path).status()).as("own %s", path).isEqualTo(200);
            assertThat(get(OTHER_MANAGER, path).status()).as("other %s", path).isEqualTo(404);
        }
        assertThat(get(MANAGER, "/candidates/" + candidateId).body().get("lastActivityAt").isNull()).isTrue();
        assertThat(get(RECRUITER, "/candidates/" + candidateId).body().get("lastActivityAt").isNull()).isFalse();
        assertThat(move(OTHER_MANAGER, applicationId, "SCREENING", null).status()).isEqualTo(404);
        assertThat(post(OTHER_MANAGER, "/jobs/" + jobId + "/close", null).status()).isEqualTo(404);
        assertThat(get(OTHER_MANAGER, "/applications?jobId=" + jobId).body().get("content")).isEmpty();
        assertThat(get(OTHER_MANAGER, "/jobs").body().get("content")).isEmpty();
        assertThat(get(MANAGER, "/applications?jobId=" + jobId).body().get("content")).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({
            "HIRING_MANAGER, POST,   /jobs",
            "INTERVIEWER,    POST,   /jobs",
            "INTERVIEWER,    PUT,    /jobs/{id}",
            "HIRING_MANAGER, POST,   /jobs/{id}/publish",
            "INTERVIEWER,    POST,   /jobs/{id}/close",
            "INTERVIEWER,    GET,    /jobs/{id}/pipeline",
            "HIRING_MANAGER, GET,    /candidates",
            "INTERVIEWER,    GET,    /candidates/{id}",
            "HIRING_MANAGER, POST,   /candidates",
            "HIRING_MANAGER, PATCH,  /candidates/{id}",
            "RECRUITER,      DELETE, /candidates/{id}",
            "HIRING_MANAGER, POST,   /applications",
            "INTERVIEWER,    GET,    /applications",
            "INTERVIEWER,    GET,    /applications/{id}",
            "INTERVIEWER,    POST,   /applications/{id}/stage",
            "INTERVIEWER,    GET,    /applications/{id}/history",
            "INTERVIEWER,    POST,   /applications/{id}/notes",
            "INTERVIEWER,    GET,    /applications/{id}/notes"})
    void rolesWithoutPermissionGet403(String role, String method, String path) {
        String token = TestTokens.token(role, UUID.randomUUID());
        // Valid bodies, so the answer is about the role and not about validation.
        Object body = path.endsWith("/stage") ? Map.of("toStage", "SCREENING")
                : path.endsWith("/notes") ? Map.of("body", "hi")
                : path.startsWith("/jobs") ? jobBody("Nope")
                : path.equals("/applications")
                ? Map.of("jobId", UUID.randomUUID(), "candidateId", UUID.randomUUID())
                : candidateBody("nope@example.com");

        Response response = call(token, method, path.replace("{id}", UUID.randomUUID().toString()),
                method.equals("GET") || method.equals("DELETE") ? null : body, null);

        assertThat(response.status()).isEqualTo(403);
        assertThat(response.problem()).isEqualTo("forbidden");
    }

    @Test
    void interviewersCanReadJobs() {
        String jobId = openJob();

        assertThat(get(INTERVIEWER, "/jobs/" + jobId).status()).isEqualTo(200);
        assertThat(get(INTERVIEWER, "/jobs").status()).isEqualTo(200);
    }

    @Test
    void notesKeepTheirAuthor() {
        String applicationId = apply(openJob(), createCandidate()).id();

        assertThat(post(MANAGER, "/applications/" + applicationId + "/notes", Map.of("body", "Call back")).status())
                .isEqualTo(201);

        JsonNode notes = get(RECRUITER, "/applications/" + applicationId + "/notes").body();
        assertThat(notes).hasSize(1);
        assertThat(notes.get(0).get("body").asString()).isEqualTo("Call back");
        assertThat(notes.get(0).get("authorId").asString()).isEqualTo(MANAGER_ID.toString());
    }

    @Test
    void deletingACandidateErasesEverythingAndTellsOtherServices() {
        String candidateId = createCandidate();
        String applicationId = apply(openJob(), candidateId).id();
        post(RECRUITER, "/applications/" + applicationId + "/notes", Map.of("body", "Personal detail"));

        assertThat(call(ADMIN, "DELETE", "/candidates/" + candidateId, null, null).status()).isEqualTo(204);

        assertThat(get(ADMIN, "/candidates/" + candidateId).status()).isEqualTo(404);
        for (String table : List.of("application WHERE candidate_id = '" + candidateId + "'",
                "note WHERE application_id = '" + applicationId + "'",
                "stage_history WHERE application_id = '" + applicationId + "'")) {
            assertThat(jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single()).as(table).isZero();
        }
        assertThat(eventTypes(candidateId)).containsExactly("CandidateCreated", "CandidateDeleted");
        // Personal data must never reach the bus.
        assertThat(jdbc.sql("SELECT payload::text FROM outbox_events WHERE aggregate_id = :id")
                .param("id", UUID.fromString(candidateId)).query(String.class).list())
                .allSatisfy(payload -> assertThat(json.readTree(payload).propertyNames())
                        .containsExactly("candidateId"));
    }

    @Test
    void candidatesSeeAndEraseTheirDataWithAPrivacyLink() {
        String candidateId = createCandidate();
        apply(openJob(), candidateId);
        assertThat(post(RECRUITER, "/candidates/" + candidateId + "/privacy-link", null).status()).isEqualTo(403);
        assertThat(post(ADMIN, "/candidates/" + UUID.randomUUID() + "/privacy-link", null).status()).isEqualTo(404);
        Map<String, Object> replaced = token(candidateId);
        Map<String, Object> token = token(candidateId);

        assertThat(post(null, "/privacy/data", replaced).status()).isEqualTo(404);
        JsonNode data = post(null, "/privacy/data", token).body();
        assertThat(data.get("firstName").asString()).isNotBlank();
        assertThat(data.get("applications")).hasSize(1);
        assertThat(jdbc.sql("SELECT token_hash FROM privacy_link WHERE candidate_id = :id")
                .param("id", UUID.fromString(candidateId)).query(String.class).single())
                .isNotEqualTo(token.get("token"));

        jdbc.sql("UPDATE privacy_link SET expires_at = now() WHERE candidate_id = :id")
                .param("id", UUID.fromString(candidateId)).update();
        assertThat(post(null, "/privacy/erase", token).status()).isEqualTo(404);
        token = token(candidateId);
        assertThat(post(null, "/privacy/erase", token).status()).isEqualTo(204);

        assertThat(get(ADMIN, "/candidates/" + candidateId).status()).isEqualTo(404);
        assertThat(eventTypes(candidateId)).contains("CandidateDeleted");
        assertThat(post(null, "/privacy/erase", token).status()).isEqualTo(404);
        assertThat(post(null, "/candidates", candidateBody("nobody@example.com")).status()).isEqualTo(401);
    }

    @Test
    void workInOtherServicesCountsAsActivity() throws Exception {
        String uploaded = createCandidate();
        String interviewed = createCandidate();
        String rated = createCandidate();
        String application = apply(openJob(), rated).body().get("id").asString();
        jdbc.sql("UPDATE candidate SET last_activity_at = now() - interval '25 months' WHERE id IN (:ids)")
                .param("ids", Stream.of(uploaded, interviewed, rated).map(UUID::fromString).toList())
                .update();

        sendResumeEvent("ResumeUploaded", UUID.randomUUID(), uploaded);
        send("evaluation.interview", "InterviewScheduled", UUID.randomUUID(), Map.of("candidateId", interviewed));
        send("evaluation.scorecard", "ScorecardSubmitted", UUID.fromString(application), Map.of("x", 1));

        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (retention(uploaded, interviewed, rated) > 0 && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(retention(uploaded, interviewed, rated)).isZero();
    }

    /** How many of them would be erased. */
    private long retention(String... candidateIds) {
        return jdbc.sql("""
                        SELECT count(*) FROM candidate WHERE id IN (:ids) AND last_activity_at < now() - interval '24 months'
                        """)
                .param("ids", Stream.of(candidateIds).map(UUID::fromString).toList())
                .query(Long.class).single();
    }

    private Map<String, Object> token(String candidateId) {
        Response link = post(ADMIN, "/candidates/" + candidateId + "/privacy-link", null);
        assertThat(link.status()).isEqualTo(201);
        return Map.of("token", link.body().get("token").asString());
    }

    @Test
    void candidatesWithoutActivityAreErasedAfterTheRetentionPeriod() {
        String old = createCandidate();
        String recent = createCandidate();
        apply(openJob(), old);
        jdbc.sql("UPDATE candidate SET last_activity_at = now() - interval '25 months' WHERE id = :id")
                .param("id", UUID.fromString(old)).update();
        jdbc.sql("UPDATE candidate SET last_activity_at = now() - interval '23 months' WHERE id = :id")
                .param("id", UUID.fromString(recent)).update();

        assertThat(retention.run()).isEqualTo(1);

        assertThat(get(ADMIN, "/candidates/" + old).status()).isEqualTo(404);
        assertThat(get(ADMIN, "/candidates/" + recent).status()).isEqualTo(200);
        assertThat(eventTypes(old)).contains("CandidateDeleted");
    }

    @Test
    void patchChangesOnlyTheGivenFields() {
        String id = createCandidate();

        JsonNode patched = call(RECRUITER, "PATCH", "/candidates/" + id,
                Map.of("location", "Mumbai", "phone", ""), null).body();

        assertThat(patched.get("location").asString()).isEqualTo("Mumbai");
        assertThat(patched.get("phone").isNull()).isTrue();
        assertThat(patched.get("firstName").asString()).isEqualTo("Asha");
        assertThat(call(RECRUITER, "PATCH", "/candidates/" + id, Map.of("firstName", " "), null).status())
                .isEqualTo(400);
    }

    @Test
    void searchFiltersPagesAndTreatsWildcardsLiterally() {
        String marker = "m" + UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < 3; i++) {
            post(RECRUITER, "/candidates", candidateBody(marker + "_" + i + "@example.com"));
        }

        JsonNode page = get(RECRUITER, "/candidates?q=" + marker.toUpperCase() + "&size=2&sort=email,asc").body();
        assertThat(page.get("content")).extracting(c -> c.get("email").asString())
                .containsExactly(marker + "_0@example.com", marker + "_1@example.com");
        assertThat(page.get("page").get("totalElements").asInt()).isEqualTo(3);
        assertThat(page.get("page").get("totalPages").asInt()).isEqualTo(2);
        assertThat(get(RECRUITER, "/candidates?q=" + marker + "%25").body().get("content")).isEmpty();
        assertThat(get(RECRUITER, "/candidates?q=asha%20rao").body().get("content")).isNotEmpty();
    }

    @Test
    void badInputGetsAClearProblem() {
        Map<String, Object> invalid = jobBody("");
        invalid.put("minYearsExperience", -1);
        Response validation = post(RECRUITER, "/jobs", invalid);
        assertThat(validation.status()).isEqualTo(400);
        assertThat(validation.body().get("errors")).extracting(e -> e.get("field").asString())
                .containsExactlyInAnyOrder("title", "minYearsExperience");

        Map<String, Object> unknownSkill = jobBody("Unknown skill");
        unknownSkill.put("skills", List.of(skill("Basket weaving", "REQUIRED", 1)));
        assertThat(post(RECRUITER, "/jobs", unknownSkill).problem()).isEqualTo("unknown-skill");

        Map<String, Object> aliasTwice = jobBody("Alias twice");
        aliasTwice.put("skills", List.of(skill("Postgres", "REQUIRED", 1), skill("PostgreSQL", "PREFERRED", 1)));
        assertThat(post(RECRUITER, "/jobs", aliasTwice).problem()).isEqualTo("duplicate-skill");

        for (String query : List.of("/jobs?sort=nonsense", "/jobs?sort=skills.skillName", "/candidates?sort=fullName",
                "/applications?sort=job.skills.skillName", "/jobs?page=2147483647&size=100")) {
            assertThat(get(RECRUITER, query).status()).as(query).isEqualTo(400);
        }
        assertThat(get(RECRUITER, "/candidates?q=%00").status()).isEqualTo(400);
        assertThat(post(RECRUITER, "/candidates", Map.of("firstName", "A\u0000", "lastName", "Rao", "email",
                UUID.randomUUID() + "@example.com", "source", "OTHER", "consentGiven", true)).status()).isEqualTo(400);
        assertThat(get(RECRUITER, "/jobs?status=NONSENSE").status()).isEqualTo(400);
        assertThat(get(RECRUITER, "/jobs/not-a-uuid").status()).isEqualTo(400);
    }

    @Test
    void candidateShowsTheStatusOfTheirNewestResume() throws Exception {
        String candidateId = createCandidate();
        UUID older = com.talentlens.common.ids.Uuids.v7();
        Thread.sleep(2);
        UUID newer = com.talentlens.common.ids.Uuids.v7();

        sendResumeEvent("ResumeUploaded", newer, candidateId);
        sendResumeEvent("ResumeParsed", newer, candidateId);
        UUID late = sendResumeEvent("ResumeParsingFailed", older, candidateId);

        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadline && jdbc.sql("SELECT count(*) FROM processed_events WHERE event_id = :id")
                .param("id", late).query(Long.class).single() == 0) {
            Thread.sleep(100);
        }
        awaitResumeStatus(candidateId, "PARSED");
        assertThat(get(RECRUITER, "/candidates/" + candidateId).body().get("latestResumeId").asString())
                .isEqualTo(newer.toString());
        // New applications use the latest resume by default.
        assertThat(apply(openJob(), candidateId).body().get("resumeId").asString()).isEqualTo(newer.toString());
    }

    private void awaitResumeStatus(String candidateId, String status) throws InterruptedException {
        String actual = null;
        for (int i = 0; i < 100 && !status.equals(actual); i++) {
            Thread.sleep(100);
            actual = get(RECRUITER, "/candidates/" + candidateId).body().get("resumeStatus").asString();
        }
        assertThat(actual).isEqualTo(status);
    }

    private UUID sendResumeEvent(String type, UUID resumeId, String candidateId) throws Exception {
        return send("resume.resume", type, resumeId, Map.of("resumeId", resumeId, "candidateId", candidateId));
    }

    private UUID send(String topic, String type, UUID aggregateId, Map<String, ?> payload) throws Exception {
        UUID eventId = UUID.randomUUID();
        kafkaTemplate.send(topic, aggregateId.toString(), json.writeValueAsString(Map.of("eventId", eventId,
                "eventType", type, "eventVersion", 1, "occurredAt", "2026-12-22T00:00:00Z", "aggregateId", aggregateId,
                "payload", payload))).get();
        return eventId;
    }

    @Test
    void openApiDocumentListsTheEndpoints() {
        JsonNode paths = call(null, "GET", "/v3/api-docs", null, null).body().get("paths");

        assertThat(paths.propertyNames()).contains("/api/v1/jobs", "/api/v1/candidates/{candidateId}",
                "/api/v1/applications/{applicationId}/stage");
    }

    private String openJob() {
        String jobId = post(RECRUITER, "/jobs", jobBody("Open job")).id();
        post(RECRUITER, "/jobs/" + jobId + "/publish", null);
        return jobId;
    }

    private String createCandidate() {
        return post(RECRUITER, "/candidates", candidateBody(UUID.randomUUID() + "@example.com")).id();
    }

    private Response apply(String jobId, String candidateId) {
        return post(RECRUITER, "/applications", Map.of("jobId", jobId, "candidateId", candidateId));
    }

    private Response move(String token, String applicationId, String stage, String reason) {
        return post(token, "/applications/" + applicationId + "/stage",
                reason == null ? Map.of("toStage", stage) : Map.of("toStage", stage, "reason", reason));
    }

    private static Map<String, Object> jobBody(String title) {
        return new java.util.HashMap<>(Map.of("title", title, "employmentType", "FULL_TIME",
                "description", "Build services", "minYearsExperience", 3, "hiringManagerId", MANAGER_ID,
                "skills", List.of(skill("AWS", "PREFERRED", 2), skill("Postgres", "REQUIRED", 3),
                        skill("Java", "REQUIRED", 5))));
    }

    private static Map<String, Object> skill(String name, String requirement, int importance) {
        return Map.of("name", name, "requirement", requirement, "importance", importance);
    }

    private static Map<String, Object> candidateBody(String email) {
        return Map.of("firstName", "Asha", "lastName", "Rao", "email", email, "phone", "+91 98765 43210",
                "source", "REFERRAL", "consentGiven", true);
    }

    private List<String> eventTypes(String aggregateId) {
        return jdbc.sql("SELECT event_type FROM outbox_events WHERE aggregate_id = :id ORDER BY created_at")
                .param("id", UUID.fromString(aggregateId)).query(String.class).list();
    }

    private List<JsonNode> pollEvents(String topic, String key, int expected) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, String.join(",", kafka.getBootstrapServers()),
                ConsumerConfig.GROUP_ID_CONFIG, "ats-it-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<JsonNode> events = new ArrayList<>();
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (events.size() < expected && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(300)).forEach(record -> {
                    if (record.key().equals(key)) {
                        events.add(json.readTree(record.value()));
                    }
                });
            }
        }
        return events;
    }

    private Response get(String token, String path) {
        return call(token, "GET", path, null, null);
    }

    private Response post(String token, String path, Object body) {
        return call(token, "POST", path, body, null);
    }

    private Response put(String token, String path, Object body, String ifMatch) {
        return call(token, "PUT", path, body, ifMatch);
    }

    private Response call(String token, String method, String path, Object body, String ifMatch) {
        String prefix = path.startsWith("/v3/") ? "" : "/api/v1";
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + prefix + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response, response.body().isBlank() ? null : json.readTree(response.body()));
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private record Response(HttpResponse<String> raw, JsonNode body) {

        int status() {
            return raw.statusCode();
        }

        String header(String name) {
            return raw.headers().firstValue(name).orElse(null);
        }

        String id() {
            assertThat(status()).as(raw.body()).isEqualTo(201);
            return body.get("id").asString();
        }

        /** The slug at the end of the problem type URI. */
        String problem() {
            String type = body.get("type").asString();
            return type.substring(type.lastIndexOf('/') + 1);
        }
    }
}
