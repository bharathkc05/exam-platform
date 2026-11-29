package com.examplatform.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.shared.security.WebSecurityProperties;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.time.Instant;
import java.util.Date;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.util.UriComponentsBuilder;

class GoogleOAuthTest {

    private static final String CLIENT = "client-123.apps.googleusercontent.com";

    private RSAKey key;
    private GoogleOAuth google;

    @BeforeEach
    void setUp() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("k1").generate();
        google = new GoogleOAuth(new GoogleOAuth.Properties(CLIENT, "secret"),
                new WebSecurityProperties("https://exam.example/", "https://files.exam.example", "wss://live.exam.example"));
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build();
        decoder.setJwtValidator(GoogleOAuth.validator(CLIENT));
        google.useDecoder(decoder);
    }

    private String token(Consumer<JWTClaimsSet.Builder> tweak) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer("https://accounts.google.com").audience(CLIENT).subject("google-sub-1")
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)))
                .claim("email", "Asha@Example.com").claim("email_verified", true).claim("name", "Asha Rao")
                .claim("nonce", "n-1");
        tweak.accept(claims);
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    @Test
    @DisplayName("AUTH-9: a valid Google ID token yields the subject, email and name")
    void acceptsValidToken() throws Exception {
        GoogleOAuth.GoogleIdentity identity = google.verify(token(c -> { }), "n-1");
        assertThat(identity).isEqualTo(new GoogleOAuth.GoogleIdentity("google-sub-1", "Asha@Example.com", "Asha Rao"));
    }

    @Test
    @DisplayName("AUTH-9: tokens for another app, from another issuer, expired, replayed or with an unverified email are refused")
    void refusesBadTokens() throws Exception {
        String otherAudience = token(c -> c.audience("someone-else"));
        String otherIssuer = token(c -> c.issuer("https://evil.example"));
        String expired = token(c -> c.expirationTime(Date.from(Instant.now().minusSeconds(600))));
        String unverified = token(c -> c.claim("email_verified", false));
        for (String bad : new String[] {otherAudience, otherIssuer, expired}) {
            assertThatThrownBy(() -> google.verify(bad, "n-1")).isInstanceOf(GoogleOAuth.GoogleSignInException.class)
                    .extracting("code").isEqualTo("google_failed");
        }
        assertThatThrownBy(() -> google.verify(token(c -> { }), "another-nonce"))
                .isInstanceOf(GoogleOAuth.GoogleSignInException.class);
        assertThatThrownBy(() -> google.verify(unverified, "n-1")).extracting("code").isEqualTo("google_email_unverified");
    }

    @Test
    @DisplayName("AUTH-9: the consent URL carries state, nonce, an S256 PKCE challenge and our callback")
    void authorizationUrl() {
        GoogleOAuth.Pending pending = google.newPending();
        URI uri = google.authorizationUri(pending);
        var query = UriComponentsBuilder.fromUri(uri).build().getQueryParams();
        assertThat(uri.getHost()).isEqualTo("accounts.google.com");
        assertThat(query.getFirst("client_id")).isEqualTo(CLIENT);
        assertThat(query.getFirst("state")).isEqualTo(pending.state());
        assertThat(query.getFirst("nonce")).isEqualTo(pending.nonce());
        assertThat(query.getFirst("code_challenge")).isEqualTo(GoogleOAuth.challenge(pending.codeVerifier()));
        assertThat(query.getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(query.getFirst("redirect_uri")).contains("exam.example").contains("google");
        assertThat(google.enabled()).isTrue();
    }
}
