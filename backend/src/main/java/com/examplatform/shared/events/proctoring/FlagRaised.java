package com.examplatform.shared.events.proctoring;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A risk flag (PRD FLG-1) on {@code proctoring.telemetry.flagged}, keyed by attemptId. Client flags are debounced
 * by proctoring; server-sourced flags (DEVICE_CHANGE, LATE_SYNC_REJECTED, HEARTBEAT_LOST) are emitted by the
 * module that observes them. Proctoring persists flags and scores risk (M8); flags never change marks or attempt
 * state (FLG-4).
 *
 * @param code       a code from the PRD FLG-2 catalog, e.g. {@code DEVICE_CHANGE}
 * @param source     CLIENT, SERVER, REVIEWER or POST_EXAM
 * @param clientTime when the client observed it, or {@code null} for server-sourced flags
 * @param details    IDs and small facts only, never answers or personal free text (invariant 11)
 * @param flagId     the stored {@code proctoring.risk_flags} row when the producer already persisted it (client
 *                   telemetry, added M6); {@code null} for server flags, which proctoring stores on consumption
 */
public record FlagRaised(
        UUID attemptId,
        UUID examId,
        UUID userId,
        String code,
        String source,
        Instant serverTime,
        Instant clientTime,
        long durationMs,
        int count,
        Map<String, String> details,
        UUID flagId) {

    public static final String TYPE = "FlagRaised";
    public static final String SOURCE_SERVER = "SERVER";
    public static final String SOURCE_CLIENT = "CLIENT";

    public FlagRaised {
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(examId, "examId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(serverTime, "serverTime");
        if (count < 1) {
            throw new IllegalArgumentException("count must be >= 1");
        }
        details = details == null ? Map.of() : Map.copyOf(details);
    }

    /** A single server-observed occurrence. */
    public static FlagRaised server(UUID attemptId, UUID examId, UUID userId, String code, Instant at,
                                    Map<String, String> details) {
        return new FlagRaised(attemptId, examId, userId, code, SOURCE_SERVER, at, null, 0, 1, details, null);
    }
}
