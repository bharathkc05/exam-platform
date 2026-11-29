package com.examplatform.identity.application;

import com.examplatform.shared.security.WebSecurityProperties;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * PRD AUTH-9, ARCHITECTURE AD-26: "Sign in with Google" as an OpenID Connect authorization-code flow with PKCE and a
 * nonce, done by hand over {@link RestClient} and the JOSE library the app already uses for its own tokens (no OAuth
 * client starter, no Google script on our pages, so the CSP stays {@code 'self'}). The ID token is verified against
 * Google's published keys, issuer, audience, expiry and nonce; only a verified email is trusted.
 */
@Component
public class GoogleOAuth {

    static final String AUTHORIZE = "https://accounts.google.com/o/oauth2/v2/auth";
    static final String TOKEN = "https://oauth2.googleapis.com/token";
    static final String JWKS = "https://www.googleapis.com/oauth2/v3/certs";
    static final List<String> ISSUERS = List.of("https://accounts.google.com", "accounts.google.com");
    public static final String CALLBACK_PATH = "/api/auth/google/callback";

    /** Client credentials from Google Cloud Console; Google sign-in is off while the ID is empty. */
    @ConfigurationProperties("app.google")
    public record Properties(String clientId, String clientSecret) {
    }

    /** What the browser must remember between start and callback (kept in a short-lived HttpOnly cookie). */
    public record Pending(String state, String codeVerifier, String nonce) {
    }

    /** The verified identity from Google's ID token. */
    public record GoogleIdentity(String subject, String email, String name) {
    }

    /** Google sign-in did not produce a verified identity. The code is shown on the sign-in page. */
    public static class GoogleSignInException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String code;

        GoogleSignInException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Properties props;
    private final String redirectUri;
    private final RestClient http;
    private volatile JwtDecoder decoder;

    GoogleOAuth(Properties props, WebSecurityProperties web) {
        this.props = props;
        String origin = web.publicOrigin().endsWith("/")
                ? web.publicOrigin().substring(0, web.publicOrigin().length() - 1) : web.publicOrigin();
        this.redirectUri = origin + CALLBACK_PATH;
        SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(Duration.ofSeconds(5));
        requests.setReadTimeout(Duration.ofSeconds(10));
        this.http = RestClient.builder().requestFactory(requests).build();
    }

    public boolean enabled() {
        return props.clientId() != null && !props.clientId().isBlank()
                && props.clientSecret() != null && !props.clientSecret().isBlank();
    }

    public Pending newPending() {
        return new Pending(random(), random() + random(), random());
    }

    /** Where to send the browser: Google's consent screen for openid, email and profile. */
    public URI authorizationUri(Pending pending) {
        return UriComponentsBuilder.fromUriString(AUTHORIZE)
                .queryParam("client_id", props.clientId())
                .queryParam("redirect_uri", redirectUri)
                .queryParam("response_type", "code")
                .queryParam("scope", "openid email profile")
                .queryParam("state", pending.state())
                .queryParam("nonce", pending.nonce())
                .queryParam("code_challenge", challenge(pending.codeVerifier()))
                .queryParam("code_challenge_method", "S256")
                .queryParam("prompt", "select_account")
                .encode()
                .build()
                .toUri();
    }

    /** Exchanges the code and verifies the ID token. */
    public GoogleIdentity exchange(String code, Pending pending) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("code", code);
        form.add("client_id", props.clientId());
        form.add("client_secret", props.clientSecret());
        form.add("redirect_uri", redirectUri);
        form.add("grant_type", "authorization_code");
        form.add("code_verifier", pending.codeVerifier());
        Map<?, ?> response;
        try {
            response = http.post().uri(TOKEN).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve().body(Map.class);
        } catch (RestClientException e) {
            throw new GoogleSignInException("google_unreachable", "token exchange failed: " + e.getClass().getSimpleName());
        }
        Object idToken = response == null ? null : response.get("id_token");
        if (!(idToken instanceof String token)) {
            throw new GoogleSignInException("google_failed", "no id_token in the token response");
        }
        return verify(token, pending.nonce());
    }

    GoogleIdentity verify(String idToken, String nonce) {
        Jwt jwt;
        try {
            jwt = decoder().decode(idToken);
        } catch (JwtException e) {
            throw new GoogleSignInException("google_failed", "id_token rejected: " + e.getClass().getSimpleName());
        }
        if (!Objects.equals(nonce, jwt.getClaimAsString("nonce"))) {
            throw new GoogleSignInException("google_failed", "nonce mismatch");
        }
        String email = jwt.getClaimAsString("email");
        if (email == null || !Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified"))) {
            throw new GoogleSignInException("google_email_unverified", "Google did not verify this email address");
        }
        return new GoogleIdentity(jwt.getSubject(), email, jwt.getClaimAsString("name"));
    }

    private JwtDecoder decoder() {
        JwtDecoder current = decoder;
        if (current == null) {
            NimbusJwtDecoder built = NimbusJwtDecoder.withJwkSetUri(JWKS).build();
            built.setJwtValidator(validator(props.clientId()));
            decoder = built;
            current = built;
        }
        return current;
    }

    /** Expiry/not-before, Google as issuer and this app as audience. */
    static OAuth2TokenValidator<Jwt> validator(String clientId) {
        OAuth2TokenValidator<Jwt> issuer = jwt -> ISSUERS.contains(jwt.getClaimAsString("iss"))
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "issuer", null));
        OAuth2TokenValidator<Jwt> audience = jwt -> jwt.getAudience() != null && jwt.getAudience().contains(clientId)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "audience", null));
        return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefault(), issuer, audience);
    }

    /** Tests verify locally signed tokens with their own decoder. */
    void useDecoder(JwtDecoder testDecoder) {
        this.decoder = testDecoder;
    }

    static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String random() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
