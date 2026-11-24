package com.examplatform.shared.events.audit;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One security- or fairness-relevant action for the hash-chained audit log (PRD AUD-1). Published on
 * {@code audit.trail.immutable}; the audit module's single writer appends it (AD-11). {@code details} carries
 * before/after summaries and IDs only: never passwords, tokens, answers or personal free text (invariant 11).
 *
 * @param actorId   the acting user, or {@code null} for the system
 * @param actorRole the actor's role at the time, or {@code SYSTEM}
 * @param ip        the actor's client IP as observed by the server, or {@code null}
 */
public record AuditEvent(
        UUID actorId,
        String actorRole,
        String action,
        String targetType,
        UUID targetId,
        UUID examId,
        UUID attemptId,
        String ip,
        String reason,
        Map<String, Object> details) {

    public static final String TYPE = "AuditEvent";

    public AuditEvent {
        Objects.requireNonNull(actorRole, "actorRole");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(targetType, "targetType");
        details = details == null ? Map.of() : Map.copyOf(details);
    }
}
