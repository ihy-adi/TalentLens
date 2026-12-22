package com.talentlens.resume;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return new PostgreSQLContainer("postgres:17.12-alpine");
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return new KafkaContainer("apache/kafka:4.4.0");
    }

    // Same image as docker-compose.yml.
    @Bean
    GenericContainer<?> minioContainer() {
        return new GenericContainer<>("chainguard/minio:latest")
                .withCommand("server", "/data")
                .withEnv("MINIO_ROOT_USER", "test-user")
                .withEnv("MINIO_ROOT_PASSWORD", "test-password")
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));
    }

    @Bean
    DynamicPropertyRegistrar minioProperties(@Qualifier("minioContainer") GenericContainer<?> minioContainer) {
        return registry -> {
            String endpoint = "http://" + minioContainer.getHost() + ":" + minioContainer.getMappedPort(9000);
            registry.add("talentlens.storage.endpoint", () -> endpoint);
            registry.add("talentlens.storage.public-endpoint", () -> endpoint);
            registry.add("talentlens.storage.access-key", () -> "test-user");
            registry.add("talentlens.storage.secret-key", () -> "test-password");
        };
    }
}
