package com.examplatform.identity.persistence;

import com.examplatform.identity.domain.ActionToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ActionTokenRepository extends JpaRepository<ActionToken, UUID> {

    Optional<ActionToken> findByTokenHash(byte[] tokenHash);

    /** A newly issued token supersedes every open token of the same purpose. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ActionToken t set t.usedAt = :now where t.userId = :userId and t.purpose = :purpose and t.usedAt is null")
    int supersede(UUID userId, ActionToken.Purpose purpose, Instant now);
}
