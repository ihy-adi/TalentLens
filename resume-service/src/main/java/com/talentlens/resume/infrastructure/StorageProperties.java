package com.talentlens.resume.infrastructure;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param endpoint       where this service reaches the object store
 * @param publicEndpoint where clients reach it; the host is part of a download link's signature
 */
@ConfigurationProperties("talentlens.storage")
public record StorageProperties(URI endpoint, URI publicEndpoint, String bucket, String accessKey, String secretKey) {

    @Override
    public String toString() {
        return "StorageProperties[endpoint=" + endpoint + ", bucket=" + bucket + "]";
    }
}
