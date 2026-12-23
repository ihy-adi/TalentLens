package com.talentlens.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import co.elastic.clients.transport.rest5_client.low_level.ResponseException;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import com.talentlens.common.events.EventEnvelope;
import com.talentlens.common.ids.Uuids;
import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.matching.application.ScoringWorker;
import com.talentlens.matching.infrastructure.CandidateIndex;
import com.talentlens.matching.infrastructure.IndexTasks;
import com.talentlens.matching.infrastructure.ProfileRepository;
import com.talentlens.matching.infrastructure.ScoreRepository;
import org.apache.kafka.clients.producer.ProducerRecord;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Feeds events through Kafka and reads the results over HTTP, against real Postgres and Elasticsearch. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestTokens.class})
class MatchingApiIT {

    private static final String ADMIN = TestTokens.token("ADMIN", UUID.randomUUID());
    private static final String RECRUITER = TestTokens.token("RECRUITER", UUID.randomUUID());
    private static final Duration SOON = Duration.ofSeconds(30);
    private static final String DESCRIPTION = "We are deploying event-driven payment services and mentoring engineers.";
    private static final String TEXT = "Deployed payment services. Mentored two engineers.";

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    int port;
    @Autowired
    JsonMapper json;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    Rest5Client search;
    @Autowired
    ElasticsearchContainer elasticsearch;
    @Autowired
    CandidateIndex index;
    @Autowired
    IndexTasks indexTasks;
    @Autowired
    ProfileRepository profiles;
    @Autowired
    ScoreRepository scores;
    @Autowired
    OutboxPublisher outboxPublisher;
    @Autowired
    TransactionTemplate tx;

    /** The plan's "done when" for this phase. */
    @Test
    void ranksTenApplicantsAndExplainsEveryScore() throws Exception {
        UUID job = publishJob(UUID.randomUUID());
        List<String> all = List.of("java", "kafka", "kubernetes", "docker");
        for (int i = 0; i < 10; i++) {
            apply(job, candidateWithResume(all.subList(0, i % 5), i / 2.0, TEXT));
        }

        JsonNode ranking = awaitRanking(job, 10);

        assertThat(ranking.get("algorithmVersion").asString()).isEqualTo("v1.0");
        List<Double> totals = ranking.get("content").valueStream().map(a -> a.get("totalScore").asDouble()).toList();
        assertThat(totals).isSortedAccordingTo((a, b) -> Double.compare(b, a));
        assertThat(totals.getFirst()).isGreaterThan(totals.getLast());
        assertThat(ranking.get("content").get(0).get("rank").asInt()).isEqualTo(1);
        for (JsonNode ranked : ranking.get("content")) {
            JsonNode score = score(ranked.get("applicationId").asString());
            double sum = 0;
            for (JsonNode component : score.get("components")) {
                if (!component.get("score").isNull()) {
                    sum += component.get("score").asDouble() * component.get("weight").asDouble();
                }
            }
            assertThat(score.get("totalScore").asDouble()).isCloseTo(sum * 100, org.assertj.core.data.Offset.offset(0.06));
            assertThat(score.get("explanation")).hasSize(4);
        }
    }

    @Test
    void textScoreIgnoresWordFormsAndOtherApplicants() throws Exception {
        UUID job = publishJob(UUID.randomUUID());
        UUID first = apply(job, candidateWithResume(List.of("java"), 5, TEXT));
        JsonNode before = awaitScore(first, "COMPUTED").get("components").get("textRelevance");
        // deploy, payment, servic, mentor, engin of: deploy, event, driven, payment, servic, mentor, engin
        assertThat(before.get("matchedTerms").asInt()).isEqualTo(5);
        assertThat(before.get("totalTerms").asInt()).isEqualTo(7);

        apply(job, candidateWithResume(List.of("java"), 5, DESCRIPTION));
        apply(job, candidateWithResume(List.of("java"), 5, "Gardening"));
        awaitRanking(job, 3);
        call(RECRUITER, "POST", "/jobs/" + job + "/rankings/recompute", null);
        awaitIdle(job);

        assertThat(score(first).get("components").get("textRelevance")).isEqualTo(before);
    }

    @Test
    void equalProfilesShareARankAndFiltersKeepIt() throws Exception {
        UUID job = publishJob(UUID.randomUUID());
        UUID best = apply(job, candidateWithResume(List.of("java", "kafka", "kubernetes"), 9, TEXT));
        UUID twinA = apply(job, candidateWithResume(List.of("java", "kafka"), 5, TEXT));
        UUID twinB = apply(job, candidateWithResume(List.of("java", "kafka"), 5, TEXT));
        UUID weak = apply(job, candidateWithResume(List.of(), 1, ""));
        awaitRanking(job, 4);

        assertThat(ranks(job, "")).containsExactlyInAnyOrderEntriesOf(
                Map.of(best.toString(), 1, twinA.toString(), 2, twinB.toString(), 2, weak.toString(), 4));
        assertThat(ranks(job, "?includeBelowThreshold=false")).doesNotContainKey(weak.toString()).hasSize(3);
        assertThat(ranks(job, "?size=1&page=3")).containsExactlyEntriesOf(Map.of(weak.toString(), 4));
        assertThat(ranks(job, "?size=1&page=9")).isEmpty();
        // Moving on in the pipeline does not change the rank, whichever stage is shown.
        awaitProcessed(send("ats.application", "ApplicationStageChanged", weak,
                Map.of("applicationId", weak, "jobId", job, "toStage", "SCREENING", "version", 1)));
        assertThat(ranks(job, "?stage=SCREENING")).containsExactlyEntriesOf(Map.of(weak.toString(), 4));
        String bestScore = score(best).get("totalScore").asString();
        assertThat(ranks(job, "?minScore=" + bestScore)).containsOnlyKeys(best.toString());

        send("ats.application", "ApplicationStageChanged", best,
                Map.of("applicationId", best, "jobId", job, "toStage", "REJECTED", "version", 2));
        await().atMost(SOON).untilAsserted(() -> assertThat(ranks(job, "")).doesNotContainKey(best.toString())
                .containsEntry(twinA.toString(), 1));
        assertThat(ranks(job, "?stage=REJECTED")).containsExactlyEntriesOf(Map.of(best.toString(), 0));
    }

    @Test
    void eventsMayArriveInAnyOrder() throws Exception {
        UUID candidate = UUID.randomUUID();
        UUID job = UUID.randomUUID();
        UUID application = apply(job, candidate);
        parsed(candidate, Uuids.v7(), List.of("java"), 5, TEXT);
        assertThat(call(RECRUITER, "GET", "/applications/" + application + "/score", null).status()).isEqualTo(404);
        sendJob("JobPublished", job, UUID.randomUUID(), 5, 1);

        awaitScore(application, "COMPUTED");
    }

    @Test
    void waitsForAResumeAndReportsUnreadableOnes() throws Exception {
        UUID candidate = UUID.randomUUID();
        UUID job = publishJob(UUID.randomUUID());
        UUID application = apply(job, candidate);
        await().atMost(SOON).untilAsserted(() -> assertThat(score(application).get("explanation").toString())
                .contains("Waiting for a parsed resume"));
        assertThat(score(application).get("totalScore").isNull()).isTrue();

        UUID oldResume = Uuids.v7();
        Thread.sleep(2);
        UUID unreadable = Uuids.v7();
        send("resume.resume", "ResumeParsingFailed", unreadable,
                Map.of("resumeId", unreadable, "candidateId", candidate, "reason", "no text"));
        awaitScore(application, "FAILED");

        // An older resume that is parsed late is still better than nothing.
        parsed(candidate, oldResume, List.of("java"), 5, TEXT);
        awaitScore(application, "COMPUTED");
        Thread.sleep(2);
        UUID newer = Uuids.v7();
        parsed(candidate, newer, List.of("java", "kafka"), 5, TEXT);
        await().atMost(SOON).until(() -> newer.toString().equals(score(application).path("resumeId").asString("")));

        // Neither an older resume nor a newer unreadable one replaces it.
        UUID ignored = parsed(candidate, oldResume, List.of(), 0, "");
        UUID broken = Uuids.v7();
        UUID failure = send("resume.resume", "ResumeParsingFailed", broken,
                Map.of("resumeId", broken, "candidateId", candidate, "reason", "no text"));
        awaitProcessed(ignored, failure);
        assertThat(score(application).get("status").asString()).isEqualTo("COMPUTED");
        assertThat(score(application).get("resumeId").asString()).isEqualTo(newer.toString());
    }

    @Test
    void jobChangesRescoreOnlyWhenTheyMatter() throws Exception {
        UUID manager = UUID.randomUUID();
        UUID job = publishJob(manager);
        UUID open = apply(job, candidateWithResume(List.of("java"), 5, TEXT));
        UUID rejected = apply(job, candidateWithResume(List.of("java"), 5, TEXT));
        awaitRanking(job, 2);
        awaitProcessed(send("ats.application", "ApplicationStageChanged", rejected,
                Map.of("applicationId", rejected, "jobId", job, "toStage", "REJECTED", "version", 2)));
        double before = score(open).get("totalScore").asDouble();
        String computedAt = score(open).get("computedAt").asString();

        awaitProcessed(sendJob("JobUpdated", job, UUID.randomUUID(), 5, 2));
        awaitIdle(job);
        assertThat(score(open).get("computedAt").asString()).isEqualTo(computedAt);

        sendJob("JobUpdated", job, manager, 10, 4);
        await().atMost(SOON).until(() -> score(open).get("totalScore").asDouble() < before);
        assertThat(score(open).get("jobVersion").asInt()).isEqualTo(4);
        assertThat(score(rejected).get("totalScore").asDouble()).isEqualTo(before);

        awaitProcessed(sendJob("JobUpdated", job, manager, 5, 3));
        awaitIdle(job);
        assertThat(score(open).get("jobVersion").asInt()).isEqualTo(4);
    }

    @Test
    void weightsCanBeSetPerJobAndByDefault() throws Exception {
        UUID managerId = UUID.randomUUID();
        String manager = TestTokens.token("HIRING_MANAGER", managerId);
        UUID own = publishJob(managerId);
        UUID other = publishJob(UUID.randomUUID());
        UUID candidate = candidateWithResume(List.of("java"), 5, "");
        UUID ownApplication = apply(own, candidate);
        UUID otherApplication = apply(other, candidate);
        awaitScore(ownApplication, "COMPUTED");
        awaitScore(otherApplication, "COMPUTED");
        String path = "/jobs/" + own + "/scoring-weights";

        assertThat(call(manager, "GET", path, null).body().get("jobSpecific").asBoolean()).isFalse();
        assertThat(call(manager, "PUT", path, weights(0, 0, 1, 0)).status()).isEqualTo(200);
        await().atMost(SOON).until(() -> total(ownApplication) == 100.0);
        assertThat(call(manager, "PUT", "/jobs/" + other + "/scoring-weights", weights(0, 0, 1, 0)).status())
                .isEqualTo(404);
        assertThat(call(manager, "PUT", path, weights(0.5, 0.5, 0.5, 0)).status()).isEqualTo(422);
        assertThat(call(manager, "PUT", path, weights(2, -1, 0, 0)).status()).isEqualTo(400);
        assertThat(call(manager, "PUT", path, Map.of("experience", 1)).status()).isEqualTo(400);

        try {
            assertThat(call(ADMIN, "PUT", "/scoring-weights/default", weights(1, 0, 0, 0)).status()).isEqualTo(200);
            await().atMost(SOON).until(() -> total(otherApplication) == 50.0);
            assertThat(total(ownApplication)).isEqualTo(100.0);

            assertThat(call(manager, "DELETE", path, null).status()).isEqualTo(204);
            await().atMost(SOON).until(() -> total(ownApplication) == 50.0);
        } finally {
            call(ADMIN, "PUT", "/scoring-weights/default", weights(0.5, 0.15, 0.2, 0.15));
        }
    }

    @Test
    void hiringManagersSeeOnlyTheirJobs() throws Exception {
        UUID managerId = UUID.randomUUID();
        UUID job = publishJob(managerId);
        UUID application = apply(job, candidateWithResume(List.of("java"), 5, TEXT));
        awaitScore(application, "COMPUTED");
        String manager = TestTokens.token("HIRING_MANAGER", managerId);
        String stranger = TestTokens.token("HIRING_MANAGER", UUID.randomUUID());

        for (String path : List.of("/jobs/" + job + "/rankings", "/applications/" + application + "/score",
                "/jobs/" + job + "/scoring-weights")) {
            assertThat(call(manager, "GET", path, null).status()).as(path).isEqualTo(200);
            assertThat(call(stranger, "GET", path, null).status()).as(path).isEqualTo(404);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "INTERVIEWER,    GET,    /jobs/{id}/rankings",
            "INTERVIEWER,    GET,    /applications/{id}/score",
            "INTERVIEWER,    GET,    /jobs/{id}/scoring-weights",
            "HIRING_MANAGER, POST,   /jobs/{id}/rankings/recompute",
            "RECRUITER,      DELETE, /jobs/{id}/scoring-weights"})
    void rolesWithoutPermissionGet403(String role, String method, String path) {
        assertThat(call(TestTokens.token(role, UUID.randomUUID()), method,
                path.replace("{id}", UUID.randomUUID().toString()), null).status()).isEqualTo(403);
    }

    @Test
    void onlyAdminsChangeTheDefaultWeights() {
        for (String role : List.of("RECRUITER", "HIRING_MANAGER", "INTERVIEWER")) {
            assertThat(call(TestTokens.token(role, UUID.randomUUID()), "PUT", "/scoring-weights/default",
                    weights(1, 0, 0, 0)).status()).as(role).isEqualTo(403);
        }
        assertThat(call(RECRUITER, "PUT", "/jobs/" + UUID.randomUUID() + "/scoring-weights", weights(1, 0, 0, 0))
                .status()).isEqualTo(403);
    }

    @ParameterizedTest
    @ValueSource(strings = {"size=0", "size=101", "page=-1", "minScore=101", "stage=NOPE"})
    void invalidParametersGet400(String query) throws Exception {
        assertThat(call(RECRUITER, "GET", "/jobs/" + publishJob(null) + "/rankings?" + query, null).status())
                .isEqualTo(400);
    }

    @Test
    void publishesAScoreOnceUntilItChanges() throws Exception {
        UUID job = publishJob(UUID.randomUUID());
        UUID application = apply(job, candidateWithResume(List.of("java"), 5, TEXT));
        String total = awaitScore(application, "COMPUTED").get("totalScore").asString();
        call(RECRUITER, "POST", "/jobs/" + job + "/rankings/recompute", null);
        awaitIdle(job);

        List<JsonNode> events = outbox(application);
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().propertyNames())
                .containsExactlyInAnyOrder("applicationId", "jobId", "totalScore", "algorithmVersion");
        assertThat(events.getFirst().get("totalScore").asString()).isEqualTo(total);

        sendJob("JobUpdated", job, null, 50, 2);
        await().atMost(SOON).until(() -> outbox(application).size() == 2);
    }

    @Test
    void aStageChangeArrivingBeforeItsApplicationIsKept() throws Exception {
        UUID job = publishJob(UUID.randomUUID());
        UUID application = UUID.randomUUID();
        awaitProcessed(send("ats.application", "ApplicationStageChanged", application, Map.of("applicationId",
                application, "jobId", job, "toStage", "REJECTED", "version", 1)));
        awaitProcessed(applyEvent(application, job, candidateWithResume(List.of("java"), 5, TEXT)));

        assertThat(call(RECRUITER, "GET", "/jobs/" + job + "/rankings", null).body().get("content")).isEmpty();
        assertThat(ranks(job, "?stage=REJECTED")).containsOnlyKeys(application.toString());
    }

    @Test
    void scoreEventsContinueTheTraceOfTheApplication() throws Exception {
        UUID job = publishJob(UUID.randomUUID());
        UUID candidate = candidateWithResume(List.of("java"), 5, TEXT);
        UUID application = UUID.randomUUID();
        EventEnvelope event = new EventEnvelope(UUID.randomUUID(), "ApplicationSubmitted", 1, Instant.now(), application,
                "apply-trace", json.valueToTree(Map.of("applicationId", application, "jobId", job, "candidateId",
                candidate, "appliedAt", Instant.now().toString(), "version", 0)));
        var message = new ProducerRecord<>("ats.application", application.toString(), json.writeValueAsString(event));
        message.headers().add("traceId", "apply-trace".getBytes(StandardCharsets.UTF_8));
        kafka.send(message).get();

        awaitScore(application, "COMPUTED");
        assertThat(jdbc.sql("SELECT trace_id FROM outbox_events WHERE aggregate_id = :id").param("id", application)
                .query(String.class).single()).isEqualTo("apply-trace");
    }

    @Test
    void erasingACandidateRemovesEverythingForGood() throws Exception {
        UUID job = publishJob(UUID.randomUUID());
        UUID candidate = candidateWithResume(List.of("java"), 5, TEXT);
        UUID application = apply(job, candidate);
        awaitScore(application, "COMPUTED");
        assertThat(documentExists(candidate)).isTrue();

        send("ats.candidate", "CandidateDeleted", candidate, Map.of("candidateId", candidate));

        await().atMost(SOON).until(() -> !documentExists(candidate));
        assertThat(call(RECRUITER, "GET", "/applications/" + application + "/score", null).status()).isEqualTo(404);
        assertThat(outbox(application)).isEmpty();

        // Late events do not bring the candidate back.
        awaitProcessed(parsed(candidate, Uuids.v7(), List.of("java"), 5, TEXT), applyEvent(UUID.randomUUID(), job, candidate));
        assertThat(count("candidate_profile", candidate) + count("match_score", candidate)).isZero();
    }

    /** Nothing is lost while the search engine is unreachable, and its index can be rebuilt. */
    @Test
    void survivesASearchOutageAndALostIndex() throws Exception {
        UUID job = publishJob(UUID.randomUUID());
        UUID first = apply(job, candidateWithResume(List.of("java"), 5, TEXT));
        double expected = awaitScore(first, "COMPUTED").get("totalScore").asDouble();

        UUID second;
        elasticsearch.getDockerClient().pauseContainerCmd(elasticsearch.getContainerId()).exec();
        try {
            UUID candidate = UUID.randomUUID();
            second = apply(job, candidate);
            awaitProcessed(parsed(candidate, Uuids.v7(), List.of("java"), 5, TEXT));
            assertThat(call(RECRUITER, "GET", "/jobs/" + job + "/rankings", null).status()).isEqualTo(200);
        } finally {
            elasticsearch.getDockerClient().unpauseContainerCmd(elasticsearch.getContainerId()).exec();
        }
        await().atMost(Duration.ofSeconds(60)).until(() -> total(second) == expected);

        // Nobody scores this candidate, so only the full rebuild can bring the document back.
        UUID withoutApplication = candidateWithResume(List.of("java"), 5, TEXT);
        await().atMost(SOON).until(() -> documentExists(withoutApplication));
        search.performRequest(new Request("DELETE", "/candidate_profiles_v1"));
        call(RECRUITER, "POST", "/jobs/" + job + "/rankings/recompute", null);
        await().atMost(Duration.ofSeconds(60)).until(() -> queued(job) == 0);
        await().atMost(SOON).until(() -> documentExists(withoutApplication));
        assertThat(total(first)).isEqualTo(expected);
        assertThat(total(second)).isEqualTo(expected);
    }

    @Test
    void erasingWhileTheIndexIsMissingDoesNotBlockScoring() throws Exception {
        UUID candidate = candidateWithResume(List.of("java"), 5, TEXT);
        await().atMost(SOON).until(() -> documentExists(candidate));
        search.performRequest(new Request("DELETE", "/candidate_profiles_v1"));

        send("ats.candidate", "CandidateDeleted", candidate, Map.of("candidateId", candidate));

        UUID application = apply(publishJob(null), candidateWithResume(List.of("java"), 5, TEXT));
        awaitScore(application, "COMPUTED");
        assertThat(documentExists(candidate)).isFalse();
    }

    @Test
    void aDocumentThatCannotBeWrittenHoldsUpOnlyItsOwnCandidate() throws Exception {
        UUID job = publishJob(null);
        UUID indexed = apply(job, candidateWithResume(List.of("java"), 5, TEXT));
        double before = awaitScore(indexed, "COMPUTED").get("totalScore").asDouble();
        blockWrites(true);
        try {
            UUID waiting = apply(job, candidateWithResume(List.of("java"), 5, TEXT));
            sendJob("JobUpdated", job, null, 50, 2);
            await().atMost(SOON).until(() -> total(indexed) < before);
            assertThat(score(waiting).get("totalScore").isNull()).isTrue();
            blockWrites(false);
            awaitScore(waiting, "COMPUTED");
        } finally {
            blockWrites(false);
        }
    }

    @Test
    void rebuildsTheIndexWhenTheDatabaseIsOlder() throws Exception {
        UUID candidate = candidateWithResume(List.of("java"), 5, TEXT);
        await().atMost(SOON).until(() -> documentExists(candidate));
        UUID unknown = UUID.randomUUID();
        Request stray = new Request("PUT", "/candidate_profiles/_doc/" + unknown);
        stray.addParameter("refresh", "true");
        stray.setJsonEntity("{\"revision\": 9000000000}");
        search.performRequest(stray);

        new ScoringWorker(index, indexTasks, profiles, scores, outboxPublisher, tx).runNext();

        await().atMost(SOON).until(() -> documentExists(candidate));
        assertThat(documentExists(unknown)).isFalse();
    }

    private void blockWrites(boolean blocked) throws Exception {
        Request request = new Request("PUT", "/candidate_profiles_v1/_settings");
        request.setJsonEntity("{\"index.blocks.write\": " + blocked + "}");
        search.performRequest(request);
    }

    // --- Events

    private UUID publishJob(UUID managerId) throws Exception {
        UUID job = UUID.randomUUID();
        awaitProcessed(sendJob("JobPublished", job, managerId, 5, 1));
        return job;
    }

    /** java weighs as much as the other two required skills together. */
    private UUID sendJob(String type, UUID job, UUID managerId, int years, long version) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>(Map.of("jobId", job, "title", "Engineer",
                "description", DESCRIPTION, "minYearsExperience", years,
                "requiredSkills", List.of(skill("java", 4), skill("kafka", 2), skill("kubernetes", 2)),
                "preferredSkills", List.of(skill("docker", 1)), "status", "OPEN", "version", version));
        payload.put("hiringManagerId", managerId);
        return send("ats.job", type, job, payload);
    }

    private UUID candidateWithResume(List<String> skills, double years, String text) throws Exception {
        UUID candidate = UUID.randomUUID();
        parsed(candidate, Uuids.v7(), skills, years, text);
        return candidate;
    }

    private UUID parsed(UUID candidate, UUID resume, List<String> skills, double years, String text) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>(Map.of("resumeId", resume, "candidateId", candidate,
                "skills", skills, "totalYearsExperience", years, "jobTitles", List.of("Engineer"),
                "anonymizedText", text, "parserVersion", "1.0.0"));
        payload.put("highestEducationLevel", null);
        return send("resume.resume", "ResumeParsed", resume, payload);
    }

    private UUID apply(UUID job, UUID candidate) throws Exception {
        UUID application = UUID.randomUUID();
        awaitProcessed(applyEvent(application, job, candidate));
        return application;
    }

    private UUID applyEvent(UUID application, UUID job, UUID candidate) throws Exception {
        return send("ats.application", "ApplicationSubmitted", application, Map.of("applicationId", application,
                "jobId", job, "candidateId", candidate, "appliedAt", Instant.now().toString(), "version", 0));
    }

    private UUID send(String topic, String type, UUID aggregateId, Map<String, ?> payload) throws Exception {
        UUID eventId = UUID.randomUUID();
        EventEnvelope event = new EventEnvelope(eventId, type, 1, Instant.now(), aggregateId, null,
                json.valueToTree(payload));
        kafka.send(topic, aggregateId.toString(), json.writeValueAsString(event)).get();
        return eventId;
    }

    private static Map<String, Object> skill(String name, int importance) {
        return Map.of("name", name, "importance", importance);
    }

    private static Map<String, Object> weights(double required, double preferred, double experience, double text) {
        return Map.of("requiredSkills", required, "preferredSkills", preferred, "experience", experience,
                "textRelevance", text);
    }

    // --- Waiting and reading

    private void awaitProcessed(UUID... eventIds) {
        await().atMost(SOON).pollInterval(Duration.ofMillis(50)).until(() -> jdbc
                .sql("SELECT count(*) FROM processed_events WHERE event_id = ANY(:ids)").param("ids", eventIds)
                .query(Long.class).single() == eventIds.length);
    }

    private JsonNode awaitScore(UUID application, String status) {
        await().atMost(SOON).untilAsserted(
                () -> assertThat(score(application).path("status").asString("")).isEqualTo(status));
        return score(application);
    }

    private JsonNode awaitRanking(UUID job, int computed) {
        await().atMost(SOON).until(() -> call(RECRUITER, "GET", "/jobs/" + job + "/rankings", null).body()
                .get("content").valueStream().filter(a -> a.get("status").asString().equals("COMPUTED")).count()
                == computed);
        return call(RECRUITER, "GET", "/jobs/" + job + "/rankings", null).body();
    }

    private void awaitIdle(UUID job) {
        await().atMost(SOON).until(() -> queued(job) == 0);
    }

    private long queued(UUID job) {
        return jdbc.sql("SELECT count(*) FROM match_score WHERE job_id = :id AND due_at IS NOT NULL")
                .param("id", job).query(Long.class).single();
    }

    private JsonNode score(Object application) {
        return call(RECRUITER, "GET", "/applications/" + application + "/score", null).body();
    }

    private double total(UUID application) {
        return score(application).path("totalScore").asDouble(-1);
    }

    private Map<String, Integer> ranks(UUID job, String query) {
        Map<String, Integer> ranks = new LinkedHashMap<>();
        call(RECRUITER, "GET", "/jobs/" + job + "/rankings" + query, null).body().get("content")
                .forEach(a -> ranks.put(a.get("applicationId").asString(), a.get("rank").asInt(0)));
        return ranks;
    }

    private List<JsonNode> outbox(UUID application) {
        return jdbc.sql("SELECT payload::text FROM outbox_events WHERE aggregate_id = :id ORDER BY id")
                .param("id", application).query(String.class).list().stream().map(json::readTree).toList();
    }

    private long count(String table, UUID candidate) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE candidate_id = :id").param("id", candidate)
                .query(Long.class).single();
    }

    private boolean documentExists(UUID candidate) throws Exception {
        try {
            return search.performRequest(new Request("GET", "/candidate_profiles/_doc/" + candidate)).getStatusCode() == 200;
        } catch (ResponseException ex) {
            return false;
        }
    }

    private Response call(String token, String method, String path, Object body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/matching" + path))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body().isBlank() ? null : json.readTree(response.body()));
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private record Response(int status, JsonNode body) {
    }
}
