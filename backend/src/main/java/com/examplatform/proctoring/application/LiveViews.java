package com.examplatform.proctoring.application;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Live proctoring DTOs (ARCHITECTURE §6.2, §6.3; PRD LIV-1, LIV-2, LIV-8). */
public final class LiveViews {

    private LiveViews() {
    }

    public record LiveExam(UUID examId, String title, String status, Instant entryOpensAt, Instant effectiveCloseAt) {
    }

    /** What a browser needs to join the exam room. */
    public record JoinToken(String url, String token, String room, String identity, Instant expiresAt) {
    }

    /**
     * One candidate on the grid.
     *
     * @param attemptId  {@code null} until the candidate starts (state {@code NOT_STARTED})
     * @param connected  {@code null} when SFU presence is unknown (Redis unavailable)
     * @param proctorIds proctors covering this candidate, for "unattended" highlighting (LIV-8)
     */
    public record Tile(UUID candidateId, String name, String externalId, UUID attemptId, String state, String band,
                       Integer score, String lastFlagCode, Instant lastFlagAt, Boolean connected, boolean camera,
                       boolean screen, List<UUID> proctorIds) {
        public Tile {
            proctorIds = List.copyOf(proctorIds);
        }
    }

    public record Staff(UUID userId, String name, boolean online) {
    }

    /** {@code GET /api/proctor/exams/{examId}/live}: the initial grid; deltas follow on the live topic. */
    public record Grid(UUID examId, String title, String status, Instant effectiveCloseAt, int recommendedPerProctor,
                       List<Tile> tiles, List<Staff> staff) {
        public Grid {
            tiles = List.copyOf(tiles);
            staff = List.copyOf(staff);
        }
    }

    /** Pushed on {@code /topic/exams/{examId}/live}. Null fields are unchanged. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = TileDelta.class, name = "tile"),
            @JsonSubTypes.Type(value = StaffDelta.class, name = "staff")
    })
    public sealed interface Delta permits TileDelta, StaffDelta {
    }

    public record TileDelta(UUID attemptId, String state, String band, String lastFlagCode, Instant lastFlagAt,
                            Boolean connected, Boolean camera, Boolean screen) implements Delta {

        static TileDelta presence(UUID attemptId, boolean connected, boolean camera, boolean screen) {
            return new TileDelta(attemptId, null, null, null, null, connected, camera, screen);
        }

        static TileDelta state(UUID attemptId, String state) {
            return new TileDelta(attemptId, state, null, null, null, null, null, null);
        }

        static TileDelta risk(UUID attemptId, String band, String lastFlagCode, Instant lastFlagAt) {
            return new TileDelta(attemptId, null, band, lastFlagCode, lastFlagAt, null, null, null);
        }
    }

    public record StaffDelta(UUID userId, boolean online) implements Delta {
    }

    /** The parts of a LiveKit webhook we use (protobuf JSON: enum names, int64 as strings). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebhookEvent(String event, Room room, Participant participant, Track track, String createdAt) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        public record Room(String name) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        public record Participant(String identity) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        public record Track(String source) {
        }
    }
}
