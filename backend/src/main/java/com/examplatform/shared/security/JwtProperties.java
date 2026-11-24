package com.examplatform.shared.security;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param signingKeyPem PEM text holding a P-256 key pair: a PKCS#8 {@code PRIVATE KEY} block and an X.509
 *                      {@code PUBLIC KEY} block. Supplied via the {@code JWT_SIGNING_KEY_PEM} environment
 *                      variable; never committed.
 */
@Validated
@ConfigurationProperties("app.jwt")
public record JwtProperties(@NotBlank String signingKeyPem) {
}
