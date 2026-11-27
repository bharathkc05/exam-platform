package com.examplatform.proctoring.domain;

import java.util.Optional;
import java.util.UUID;

/**
 * Participant identities and room names on the SFU (PRD LIV-1/2). One room per exam; a candidate is identified by
 * the attempt (so tiles map straight to attempts and nothing personal reaches LiveKit), staff by their user ID.
 */
public sealed interface LiveIdentity {

    String ROOM_PREFIX = "exam-";

    String value();

    record Candidate(UUID attemptId) implements LiveIdentity {
        @Override
        public String value() {
            return "c:" + attemptId;
        }
    }

    record Staff(UUID userId) implements LiveIdentity {
        @Override
        public String value() {
            return "s:" + userId;
        }
    }

    static String room(UUID examId) {
        return ROOM_PREFIX + examId;
    }

    /** @return the exam of a room we created, empty for any other name */
    static Optional<UUID> examOf(String room) {
        return room != null && room.startsWith(ROOM_PREFIX) ? uuid(room.substring(ROOM_PREFIX.length())) : Optional.empty();
    }

    /** @return the identity, empty for anything we did not issue */
    static Optional<LiveIdentity> parse(String identity) {
        if (identity == null || identity.length() < 3 || identity.charAt(1) != ':') {
            return Optional.empty();
        }
        return switch (identity.charAt(0)) {
            case 'c' -> uuid(identity.substring(2)).map(Candidate::new);
            case 's' -> uuid(identity.substring(2)).map(Staff::new);
            default -> Optional.empty();
        };
    }

    private static Optional<UUID> uuid(String text) {
        try {
            return Optional.of(UUID.fromString(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
