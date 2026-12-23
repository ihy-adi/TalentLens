package com.talentlens.resume;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;

import com.talentlens.common.events.EventEnvelope;
import com.talentlens.common.outbox.OutboxPublisher;
import com.talentlens.resume.application.ResumeService;
import com.talentlens.common.tracing.TraceIds;
import com.talentlens.resume.domain.Resume;
import com.talentlens.resume.domain.ResumeStatus;
import com.talentlens.resume.infrastructure.ResumeRepository;
import com.talentlens.resume.infrastructure.ResumeStorage;
import com.talentlens.resume.infrastructure.StorageProperties;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Drives the public API over HTTP against real Postgres, Kafka and MinIO. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, TestTokens.class})
class ResumeApiIT {

    private static final String ADMIN = TestTokens.token("ADMIN", UUID.randomUUID());
    private static final String RECRUITER = TestTokens.token("RECRUITER", UUID.randomUUID());
    private static final Duration SOON = Duration.ofSeconds(20);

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
    KafkaConnectionDetails kafkaConnection;
    @Autowired
    StorageProperties storageProperties;
    @Autowired
    ResumeStorage storage;
    @Autowired
    ResumeRepository resumes;
    @Autowired
    ResumeService service;
    @Autowired
    OutboxPublisher outbox;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    @Qualifier("minioContainer")
    GenericContainer<?> minio;

    @BeforeEach
    void createBucket() {
        try (S3Client s3 = S3Client.builder().endpointOverride(storageProperties.endpoint()).forcePathStyle(true)
                .region(Region.US_EAST_1).credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(storageProperties.accessKey(), storageProperties.secretKey())))
                .build()) {
            s3.createBucket(b -> b.bucket(storageProperties.bucket()));
        } catch (BucketAlreadyOwnedByYouException ignored) {
            // Created by an earlier test.
        }
    }

    @Test
    void uploadedResumeIsParsedAndAnnouncedWithoutPersonalData() throws Exception {
        UUID candidateId = UUID.randomUUID();
        Response upload = upload(RECRUITER, candidateId, "asha rao.pdf", TestDocuments.pdf(resume("Asha")));
        assertThat(upload.status()).isEqualTo(202);
        assertThat(upload.body().get("status").asString()).isEqualTo("UPLOADED");
        String id = upload.id();
        assertThat(upload.header("Location")).isEqualTo("/api/v1/resumes/" + id);

        awaitStatus(id, "PARSED");
        JsonNode parsed = get(RECRUITER, "/resumes/" + id + "/parsed").body();
        assertThat(parsed.get("skills")).extracting(s -> s.get("name").asString()).contains("java", "kafka");
        assertThat(parsed.get("totalYearsExperience").asDouble()).isEqualTo(3.0);
        assertThat(parsed.get("highestEducationLevel").asString()).isEqualTo("BACHELORS");
        assertThat(parsed.get("experience").get(0).get("company").asString()).isEqualTo("Acme");
        assertThat(parsed.get("education").get(0).get("fieldOfStudy").asString()).isEqualTo("Physics");
        assertThat(parsed.has("rawText")).isFalse();

        List<JsonNode> events = pollEvents("resume.resume", id, 2);
        assertThat(events).extracting(e -> e.get("eventType").asString())
                .containsExactly("ResumeUploaded", "ResumeParsed");
        JsonNode payload = events.get(1).get("payload");
        assertThat(payload.get("candidateId").asString()).isEqualTo(candidateId.toString());
        assertThat(payload.get("jobTitles").get(0).asString()).isEqualTo("Backend Engineer");
        assertThat(payload.toString()).doesNotContain("Asha", "example.com", "Acme University", "2019");
    }

    @Test
    void downloadLinkReturnsTheOriginalFileAsAnAttachment() throws Exception {
        byte[] file = TestDocuments.docx(resume("Mira"));
        String id = upload(RECRUITER, UUID.randomUUID(), "../../r\u00e9sum\u00e9 \"x\".docx", file).id();

        JsonNode link = get(RECRUITER, "/resumes/" + id + "/download").body();
        assertThat(Instant.parse(link.get("expiresAt").asString()))
                .isBetween(Instant.now().plusSeconds(240), Instant.now().plusSeconds(301));
        URI url = URI.create(link.get("url").asString());
        HttpResponse<byte[]> download = http.send(HttpRequest.newBuilder(url).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).isEqualTo(file);
        assertThat(download.headers().firstValue("Content-Disposition").orElseThrow())
                .startsWith("attachment").doesNotContain("..");

        URI unsigned = URI.create(url.toString().substring(0, url.toString().indexOf('?')));
        assertThat(http.send(HttpRequest.newBuilder(unsigned).build(), HttpResponse.BodyHandlers.discarding())
                .statusCode()).isEqualTo(403);
    }

    @Test
    void parsingContinuesTheTraceOfTheUpload() throws Exception {
        TraceIds.run("upload-trace", () -> resumes.insert(waitingResume(), "hash-" + UUID.randomUUID()));

        await().atMost(SOON).until(() -> jdbc.sql("SELECT count(*) FROM outbox_events WHERE trace_id = 'upload-trace'")
                .query(Long.class).single() == 1);
    }

    /** Its file does not exist, so parsing gives up and announces that. */
    private static Resume waitingResume() {
        UUID candidateId = UUID.randomUUID();
        return new Resume(UUID.randomUUID(), candidateId, "missing/" + candidateId, "a.pdf", "application/pdf", 1,
                ResumeStatus.UPLOADED, 0, null, UUID.randomUUID(), null, null, TraceIds.current());
    }

    @Test
    void sameFileTwiceIsOneResumeEvenWhenUploadedAtOnce() throws Exception {
        UUID candidateId = UUID.randomUUID();
        byte[] file = TestDocuments.pdf(resume("Dup"));

        List<Response> uploads = IntStream.range(0, 4)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> upload(RECRUITER, candidateId, "a.pdf", file)))
                .toList().stream().map(CompletableFuture::join).toList();

        assertThat(uploads).extracting(Response::status).containsOnlyOnce(202).containsOnly(200, 202);
        assertThat(uploads).extracting(Response::id).containsOnly(uploads.getFirst().id());
        assertThat(get(RECRUITER, "/candidates/" + candidateId + "/resumes").body()).hasSize(1);
    }

    @Test
    void unreadableFileFailsWithAReasonAndCanBeReparsed() throws Exception {
        String id = upload(RECRUITER, UUID.randomUUID(), "scan.pdf", TestDocuments.pdf(List.of())).id();

        awaitStatus(id, "FAILED");
        assertThat(get(RECRUITER, "/resumes/" + id).body().get("errorMessage").asString()).contains("no text");
        assertThat(get(RECRUITER, "/resumes/" + id + "/parsed").problem()).isEqualTo("resume-not-parsed");
        assertThat(pollEvents("resume.resume", id, 2)).extracting(e -> e.get("eventType").asString())
                .containsExactly("ResumeUploaded", "ResumeParsingFailed");

        assertThat(call(RECRUITER, "POST", "/resumes/" + id + "/reparse").status()).isEqualTo(403);
        assertThat(call(ADMIN, "POST", "/resumes/" + id + "/reparse").status()).isEqualTo(202);
        awaitStatus(id, "FAILED");
    }

    @Test
    void reparsingReplacesTheEarlierResult() throws Exception {
        String id = upload(RECRUITER, UUID.randomUUID(), "a.pdf", TestDocuments.pdf(resume("Again"))).id();
        awaitStatus(id, "PARSED");
        jdbc.sql("UPDATE resume_skill SET skill_name = 'outdated' WHERE resume_id = :id AND skill_name = 'java'")
                .param("id", UUID.fromString(id)).update();

        call(ADMIN, "POST", "/resumes/" + id + "/reparse");

        awaitStatus(id, "PARSED");
        assertThat(get(RECRUITER, "/resumes/" + id + "/parsed").body().get("skills"))
                .extracting(s -> s.get("name").asString()).contains("java").doesNotContain("outdated");
    }

    @Test
    void temporaryStorageFailureIsRetriedAndAPermanentOneGivesUp() throws Exception {
        UUID candidateId = UUID.randomUUID();
        UUID lost = UUID.randomUUID();
        // A row whose file is missing: every attempt fails. The last allowed attempt is next.
        jdbc.sql("""
                        INSERT INTO resume (id, candidate_id, storage_key, original_filename, content_type, size_bytes,
                                            sha256, status, uploaded_by)
                        VALUES (:id, :candidate, :key, 'x.pdf', 'application/pdf', 1, 'x', 'UPLOADED', :id)
                        """)
                .param("id", lost).param("candidate", candidateId).param("key", ResumeStorage.key(candidateId, lost))
                .update();
        await().atMost(SOON).until(() -> attempts(lost) == 1 && status(lost).equals("UPLOADED"));

        storage.put(ResumeStorage.key(candidateId, lost), TestDocuments.pdf(resume("Found")), "application/pdf");

        awaitStatus(lost.toString(), "PARSED");
        assertThat(attempts(lost)).isEqualTo(2);

        storage.delete(ResumeStorage.key(candidateId, lost));
        jdbc.sql("UPDATE resume SET status = 'UPLOADED', parse_attempts = 2, next_attempt_at = now() WHERE id = :id")
                .param("id", lost).update();
        awaitStatus(lost.toString(), "FAILED");
        assertThat(attempts(lost)).isEqualTo(3);
    }

    @Test
    void resumeOfACrashedWorkerIsPickedUpAgain() throws Exception {
        String id = upload(RECRUITER, UUID.randomUUID(), "a.pdf", TestDocuments.pdf(resume("Crash"))).id();
        awaitStatus(id, "PARSED");

        jdbc.sql("UPDATE resume SET status = 'PARSING', parse_attempts = 1, next_attempt_at = now() WHERE id = :id")
                .param("id", UUID.fromString(id)).update();

        awaitStatus(id, "PARSED");
    }

    @Test
    void hiringManagersSeeOnlyTheirApplicantsResumes() throws Exception {
        UUID managerId = UUID.randomUUID();
        UUID newManagerId = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        String manager = TestTokens.token("HIRING_MANAGER", managerId);
        String newManager = TestTokens.token("HIRING_MANAGER", newManagerId);
        String id = upload(RECRUITER, candidateId, "a.pdf", TestDocuments.pdf(resume("Own"))).id();
        awaitStatus(id, "PARSED");
        assertThat(get(manager, "/resumes/" + id).status()).isEqualTo(404);

        // The application can arrive before the job.
        send("ats.application", "ApplicationSubmitted", UUID.randomUUID(),
                Map.of("applicationId", UUID.randomUUID(), "jobId", jobId, "candidateId", candidateId));
        send("ats.job", "JobPublished", jobId, Map.of("jobId", jobId, "hiringManagerId", managerId, "version", 1));

        await().atMost(SOON).until(() -> get(manager, "/resumes/" + id).status() == 200);
        assertThat(get(manager, "/resumes/" + id + "/parsed").status()).isEqualTo(200);
        assertThat(get(manager, "/resumes/" + id + "/download").status()).isEqualTo(200);
        assertThat(get(newManager, "/resumes/" + id + "/download").status()).isEqualTo(404);

        // Reassigned; an older event arriving afterwards changes nothing.
        send("ats.job", "JobUpdated", jobId, Map.of("jobId", jobId, "hiringManagerId", newManagerId, "version", 3));
        await().atMost(SOON).until(() -> get(newManager, "/resumes/" + id).status() == 200);
        UUID stale = send("ats.job", "JobUpdated", jobId,
                Map.of("jobId", jobId, "hiringManagerId", managerId, "version", 2));
        awaitProcessed(stale);
        assertThat(get(manager, "/resumes/" + id).status()).isEqualTo(404);
    }

    @Test
    void interviewersSeeResumesOfCandidatesTheyInterview() throws Exception {
        UUID interviewerId = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID();
        UUID interviewId = UUID.randomUUID();
        String interviewer = TestTokens.token("INTERVIEWER", interviewerId);
        String id = upload(RECRUITER, candidateId, "a.pdf", TestDocuments.pdf(resume("Interviewed"))).id();
        awaitStatus(id, "PARSED");
        assertThat(get(interviewer, "/resumes/" + id).status()).isEqualTo(404);

        Map<String, Object> interview = Map.of("interviewId", interviewId, "applicationId", UUID.randomUUID(),
                "candidateId", candidateId, "interviewerId", interviewerId);
        awaitProcessed(send("evaluation.interview", "InterviewScheduled", interviewId, interview));
        assertThat(get(interviewer, "/resumes/" + id).status()).isEqualTo(200);
        assertThat(get(interviewer, "/resumes/" + id + "/parsed").status()).isEqualTo(200);
        assertThat(get(interviewer, "/resumes/" + id + "/download").status()).isEqualTo(200);
        assertThat(get(TestTokens.token("INTERVIEWER", UUID.randomUUID()), "/resumes/" + id).status()).isEqualTo(404);

        awaitProcessed(send("evaluation.interview", "InterviewCancelled", interviewId, interview));
        assertThat(get(interviewer, "/resumes/" + id).status()).isEqualTo(404);

        // A scheduling event replayed after the cancellation gives no access.
        UUID other = UUID.randomUUID();
        Map<String, Object> late = Map.of("interviewId", other, "applicationId", UUID.randomUUID(),
                "candidateId", candidateId, "interviewerId", interviewerId);
        awaitProcessed(send("evaluation.interview", "InterviewCancelled", other, late));
        awaitProcessed(send("evaluation.interview", "InterviewScheduled", other, late));
        assertThat(get(interviewer, "/resumes/" + id).status()).isEqualTo(404);
    }

    @Test
    void erasingACandidateRemovesFilesRowsAndEventsForGood() throws Exception {
        UUID candidateId = UUID.randomUUID();
        byte[] file = TestDocuments.pdf(resume("Gone"));
        String id = upload(RECRUITER, candidateId, "a.pdf", file).id();
        awaitStatus(id, "PARSED");
        String key = ResumeStorage.key(candidateId, UUID.fromString(id));
        assertThat(storage.get(key)).isEqualTo(file);

        awaitProcessed(send("ats.candidate", "CandidateDeleted", candidateId, Map.of("candidateId", candidateId)));

        assertThat(get(ADMIN, "/resumes/" + id).status()).isEqualTo(404);
        await().atMost(SOON).untilAsserted(() -> assertThatThrownBy(() -> storage.get(key))
                .isInstanceOf(NoSuchKeyException.class));
        for (String table : List.of("parsed_resume WHERE resume_id", "resume_skill WHERE resume_id",
                "outbox_events WHERE aggregate_id")) {
            assertThat(jdbc.sql("SELECT count(*) FROM " + table + " = :id").param("id", UUID.fromString(id))
                    .query(Long.class).single()).as(table).isZero();
        }
        assertThat(upload(RECRUITER, candidateId, "a.pdf", file).status()).isEqualTo(404);
    }

    /** The object store is unreachable: nothing is lost, and work resumes when it returns. */
    @Test
    void storageOutageDelaysErasureAndParsingButLosesNeither() throws Exception {
        UUID candidateId = UUID.randomUUID();
        String id = upload(RECRUITER, candidateId, "a.pdf", TestDocuments.pdf(resume("Outage"))).id();
        awaitStatus(id, "PARSED");
        String key = ResumeStorage.key(candidateId, UUID.fromString(id));
        byte[] waitingFile = TestDocuments.pdf(resume("Waiting"));
        String waiting = upload(RECRUITER, UUID.randomUUID(), "b.pdf", waitingFile).id();
        awaitStatus(waiting, "PARSED");

        minio.getDockerClient().pauseContainerCmd(minio.getContainerId()).exec();
        try {
            call(ADMIN, "POST", "/resumes/" + waiting + "/reparse");
            awaitProcessed(send("ats.candidate", "CandidateDeleted", candidateId, Map.of("candidateId", candidateId)));
            assertThat(get(ADMIN, "/resumes/" + id).status()).isEqualTo(404);
            assertThat(pendingDeletions(candidateId)).isEqualTo(2);
        } finally {
            minio.getDockerClient().unpauseContainerCmd(minio.getContainerId()).exec();
        }

        // Skip the pause between retries.
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofSeconds(1)).until(() -> {
            jdbc.sql("UPDATE file_deletion SET due_at = now() WHERE candidate_id = :id").param("id", candidateId)
                    .update();
            jdbc.sql("UPDATE resume SET next_attempt_at = now() WHERE status = 'UPLOADED'").update();
            return pendingDeletions(candidateId) == 0 && status(UUID.fromString(waiting)).equals("PARSED");
        });
        assertThatThrownBy(() -> storage.get(key)).isInstanceOf(NoSuchKeyException.class);
    }

    /** The worker has written its event but not committed when the erasure starts. */
    @Test
    void erasureWaitsForAResultThatIsBeingSaved() throws Exception {
        UUID candidateId = UUID.randomUUID();
        String id = upload(RECRUITER, candidateId, "a.pdf", TestDocuments.pdf(resume("Race"))).id();
        awaitStatus(id, "PARSED");

        CompletableFuture<Void> erasure = tx.execute(status -> {
            jdbc.sql("UPDATE resume SET parsed_at = now() WHERE id = :id").param("id", UUID.fromString(id)).update();
            outbox.publish("resume.resume", UUID.fromString(id), "ResumeParsed", 1, Map.of("late", true));
            CompletableFuture<Void> started = CompletableFuture.runAsync(() -> service.erase(candidateId));
            assertThatThrownBy(() -> started.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
            return started;
        });
        erasure.get(10, TimeUnit.SECONDS);

        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE aggregate_id = :id")
                .param("id", UUID.fromString(id)).query(Long.class).single()).isZero();
    }

    private long pendingDeletions(UUID candidateId) {
        return jdbc.sql("SELECT count(*) FROM file_deletion WHERE candidate_id = :id").param("id", candidateId)
                .query(Long.class).single();
    }

    @Test
    void unreadableEventGoesToTheDeadLetterTopicAndDoesNotBlockLaterOnes() throws Exception {
        String key = UUID.randomUUID().toString();
        kafka.send("ats.job", key, "not json").get();
        UUID jobId = UUID.randomUUID();
        awaitProcessed(send("ats.job", "JobPublished", jobId, Map.of("jobId", jobId, "version", 1)));

        assertThat(pollRaw("ats.job.DLT", key, 1)).containsExactly("not json");
    }

    @Test
    void refusesWrongTypesAndLargeFiles() throws Exception {
        UUID candidateId = UUID.randomUUID();
        assertThat(upload(RECRUITER, candidateId, "resume.pdf", "plain text".getBytes(StandardCharsets.UTF_8)).status())
                .isEqualTo(415);
        assertThat(upload(RECRUITER, candidateId, "big.pdf", new byte[5 * 1024 * 1024 + 1]).status()).isEqualTo(413);
        assertThat(upload(RECRUITER, candidateId, "bigger.pdf", new byte[10 * 1024 * 1024]).status()).isEqualTo(413);
        assertThat(call(RECRUITER, "POST", "/resumes").status()).isIn(400, 415);
        assertThat(get(RECRUITER, "/candidates/" + candidateId + "/resumes").body()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "INTERVIEWER,    GET,  /candidates/{id}/resumes",
            "INTERVIEWER,    POST, /resumes/{id}/reparse",
            "HIRING_MANAGER, GET,  /candidates/{id}/resumes",
            "HIRING_MANAGER, POST, /resumes/{id}/reparse"})
    void rolesWithoutPermissionGet403(String role, String method, String path) {
        String token = TestTokens.token(role, UUID.randomUUID());
        assertThat(call(token, method, path.replace("{id}", UUID.randomUUID().toString())).status()).isEqualTo(403);
    }

    @Test
    void hiringManagersCannotUpload() throws Exception {
        assertThat(upload(TestTokens.token("HIRING_MANAGER", UUID.randomUUID()), UUID.randomUUID(), "a.pdf",
                TestDocuments.pdf(resume("No"))).status()).isEqualTo(403);
    }

    private static List<String> resume(String name) {
        return List.of(name + " Rao", name + "@example.com", "Experience",
                "Backend Engineer | Acme | Jan 2019 - Dec 2021", "Built services in Java and Kafka",
                "Education", "B.Sc in Physics, Acme University, 2018");
    }

    private void awaitStatus(String id, String status) {
        await().atMost(SOON).untilAsserted(() -> assertThat(status(UUID.fromString(id))).isEqualTo(status));
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM resume WHERE id = :id").param("id", id).query(String.class).single();
    }

    private int attempts(UUID id) {
        return jdbc.sql("SELECT parse_attempts FROM resume WHERE id = :id").param("id", id)
                .query(Integer.class).single();
    }

    private UUID send(String topic, String type, UUID aggregateId, Map<String, ?> payload) throws Exception {
        UUID eventId = UUID.randomUUID();
        EventEnvelope event = new EventEnvelope(eventId, type, 1, Instant.now(), aggregateId, null,
                json.valueToTree(payload));
        kafka.send(topic, aggregateId.toString(), json.writeValueAsString(event)).get();
        return eventId;
    }

    private void awaitProcessed(UUID eventId) {
        await().atMost(SOON).until(() -> jdbc.sql("SELECT count(*) FROM processed_events WHERE event_id = :id")
                .param("id", eventId).query(Long.class).single() == 1);
    }

    private List<JsonNode> pollEvents(String topic, String key, int expected) {
        return pollRaw(topic, key, expected).stream().map(json::readTree).toList();
    }

    private List<String> pollRaw(String topic, String key, int expected) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, String.join(",", kafkaConnection.getBootstrapServers()),
                ConsumerConfig.GROUP_ID_CONFIG, "resume-it-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<String> values = new java.util.ArrayList<>();
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + SOON.toNanos();
            while (values.size() < expected && System.nanoTime() < deadline) {
                consumer.poll(Duration.ofMillis(300)).forEach(record -> {
                    if (key.equals(record.key())) {
                        values.add(record.value());
                    }
                });
            }
        }
        return values;
    }

    private Response upload(String token, UUID candidateId, String filename, byte[] file) {
        String boundary = "test-boundary";
        var body = new ByteArrayOutputStream();
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"candidateId\"\r\n\r\n"
                + candidateId + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + filename.replace("\"", "\\\"") + "\"\r\nContent-Type: application/pdf\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        body.writeBytes(file);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return send(request(token, "/resumes").header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())));
    }

    private Response get(String token, String path) {
        return call(token, "GET", path);
    }

    private Response call(String token, String method, String path) {
        return send(request(token, path).method(method, HttpRequest.BodyPublishers.noBody()));
    }

    private HttpRequest.Builder request(String token, String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path))
                .header("Authorization", "Bearer " + token);
    }

    private Response send(HttpRequest.Builder request) {
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response, response.body().isBlank() ? null : json.readTree(response.body()));
        } catch (IOException ex) {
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
            assertThat(status()).as(raw.body()).isIn(200, 202);
            return body.get("id").asString();
        }

        String problem() {
            String type = body.get("type").asString();
            return type.substring(type.lastIndexOf('/') + 1);
        }
    }
}
