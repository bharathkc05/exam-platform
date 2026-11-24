package com.examplatform.shared.storage;

import java.time.Instant;
import java.util.Map;

/**
 * A browser upload grant: POST {@code multipart/form-data} to {@code url} with every entry of {@code formFields}
 * followed by the {@code file} part. The storage server enforces the policy (key, type, size, expiry).
 */
public record PresignedPost(String url, String objectKey, Map<String, String> formFields, Instant expiresAt) {

    public PresignedPost {
        formFields = Map.copyOf(formFields);
    }
}
