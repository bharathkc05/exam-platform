package com.examplatform.shared.storage;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Object storage endpoints and credentials (ARCHITECTURE §6.5).
 *
 * @param internalEndpoint used by the app for HEAD/DELETE/LIST, e.g. {@code http://minio:9000}
 * @param publicEndpoint   host the browser reaches; every presigned URL is signed for it (AD-13)
 * @param region           signing region; fixed so presigning never needs a network round trip
 */
@Validated
@ConfigurationProperties("app.storage")
public record StorageProperties(
        @NotBlank String internalEndpoint,
        @NotBlank String publicEndpoint,
        @NotBlank String accessKey,
        @NotBlank String secretKey,
        @NotBlank String region,
        @NotBlank String evidenceBucket,
        @NotBlank String reportsBucket) {
}
