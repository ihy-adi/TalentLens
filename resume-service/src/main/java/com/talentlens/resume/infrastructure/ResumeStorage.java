package com.talentlens.resume.infrastructure;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import jakarta.annotation.PreDestroy;
import org.springframework.http.ContentDisposition;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** Resume files in MinIO or any S3-compatible store. Objects are private and grouped by candidate. */
@Component
public class ResumeStorage {

    // MinIO ignores the region, but it is part of the request signature.
    private static final Region REGION = Region.US_EAST_1;

    private final S3Client s3;
    private final S3Presigner presigner;
    private final String bucket;

    public ResumeStorage(StorageProperties properties) {
        var credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create(properties.accessKey(), properties.secretKey()));
        this.bucket = properties.bucket();
        this.s3 = S3Client.builder()
                .endpointOverride(properties.endpoint())
                .region(REGION)
                .credentialsProvider(credentials)
                .forcePathStyle(true)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(3)).socketTimeout(Duration.ofSeconds(15)))
                .build();
        this.presigner = S3Presigner.builder()
                .endpointOverride(properties.publicEndpoint())
                .region(REGION)
                .credentialsProvider(credentials)
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
    }

    public static String key(UUID candidateId, UUID resumeId) {
        return prefix(candidateId) + resumeId;
    }

    public void put(String key, byte[] file, String contentType) {
        s3.putObject(request -> request.bucket(bucket).key(key).contentType(contentType), RequestBody.fromBytes(file));
    }

    public byte[] get(String key) {
        return s3.getObjectAsBytes(request -> request.bucket(bucket).key(key)).asByteArray();
    }

    public void delete(String key) {
        s3.deleteObject(request -> request.bucket(bucket).key(key));
    }

    /** Lists by prefix rather than from the database, so files left by a failed upload go too. */
    public void deleteAll(UUID candidateId) {
        s3.listObjectsV2Paginator(request -> request.bucket(bucket).prefix(prefix(candidateId)))
                .contents().stream().map(S3Object::key).toList()
                .forEach(this::delete);
    }

    /** @return a link anyone holding it can use until it expires; always downloads, never renders in the browser */
    public URI downloadUrl(String key, String filename, Duration validFor) {
        String disposition = ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build()
                .toString();
        return URI.create(presigner.presignGetObject(presign -> presign
                .signatureDuration(validFor)
                .getObjectRequest(get -> get.bucket(bucket).key(key).responseContentDisposition(disposition)))
                .url().toString());
    }

    @PreDestroy
    void close() {
        s3.close();
        presigner.close();
    }

    private static String prefix(UUID candidateId) {
        return candidateId + "/";
    }
}
