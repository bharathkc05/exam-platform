package com.examplatform.identity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Single-use, time-limited token for invite acceptance (72 h, PRD USR-2) or password reset (15 min,
 * PRD AUTH-1). Only its SHA-256 hash is stored.
 */
@Entity
@Table(schema = "identity", name = "action_tokens")
public class ActionToken {

    public enum Purpose {
        INVITE(Duration.ofHours(72)),
        PASSWORD_RESET(Duration.ofMinutes(15));

        private final Duration ttl;

        Purpose(Duration ttl) {
            this.ttl = ttl;
        }

        public Duration ttl() {
            return ttl;
        }
    }

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Purpose purpose;

    @Column(name = "token_hash", nullable = false, updatable = false)
    private byte[] tokenHash;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ActionToken() {
    }

    public ActionToken(UUID id, UUID userId, Purpose purpose, byte[] tokenHash, Instant now) {
        this.id = Objects.requireNonNull(id, "id");
        this.userId = Objects.requireNonNull(userId, "userId");
        this.purpose = Objects.requireNonNull(purpose, "purpose");
        this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash").clone();
        this.createdAt = now;
        this.expiresAt = now.plus(purpose.ttl());
    }

    /** Marks the token used; fails if it was already used, has expired, or serves another purpose. */
    public void consume(Purpose expected, Instant now) {
        if (purpose != expected || usedAt != null || !now.isBefore(expiresAt)) {
            throw new IdentityRuleViolation("action token is invalid, expired or already used");
        }
        this.usedAt = now;
    }

    public UUID userId() {
        return userId;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof ActionToken other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return ActionToken.class.hashCode();
    }
}
