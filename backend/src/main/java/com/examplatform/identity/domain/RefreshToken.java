package com.examplatform.identity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;

/**
 * One rotating refresh token (PRD AUTH-2, ARCHITECTURE §6.4.4). Tokens of one login session share a
 * {@code familyId}, which is also the {@code sid} claim of the session's access tokens. Only the SHA-256 hash of
 * the opaque value is stored. Presenting a token that was already rotated means it leaked: the whole family is
 * revoked.
 */
@Entity
@Table(schema = "identity", name = "refresh_tokens")
public class RefreshToken {

    public static final Duration TTL = Duration.ofHours(8);

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "family_id", nullable = false, updatable = false)
    private UUID familyId;

    @Column(name = "token_hash", nullable = false, updatable = false)
    private byte[] tokenHash;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "replaced_by")
    private UUID replacedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @ColumnTransformer(read = "host(ip)", write = "CAST(? AS inet)")
    @Column(name = "ip", columnDefinition = "inet", updatable = false)
    private String ip;

    @Column(name = "user_agent", updatable = false)
    private String userAgent;

    protected RefreshToken() {
    }

    public RefreshToken(UUID id, UUID userId, UUID familyId, byte[] tokenHash, Instant now, String ip,
                        String userAgent) {
        this.id = Objects.requireNonNull(id, "id");
        this.userId = Objects.requireNonNull(userId, "userId");
        this.familyId = Objects.requireNonNull(familyId, "familyId");
        this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash").clone();
        this.createdAt = now;
        this.expiresAt = now.plus(TTL);
        this.ip = ip;
        this.userAgent = userAgent;
    }

    public boolean isUsable(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }

    /** Revoked for any reason (rotation, logout, family revocation, password reset). */
    public boolean wasRevoked() {
        return revokedAt != null;
    }

    /** Already exchanged for a successor: presenting it again means the token leaked (reuse). */
    public boolean wasRotated() {
        return replacedBy != null;
    }

    public UUID id() {
        return id;
    }

    public UUID userId() {
        return userId;
    }

    public UUID familyId() {
        return familyId;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof RefreshToken other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return RefreshToken.class.hashCode();
    }
}
