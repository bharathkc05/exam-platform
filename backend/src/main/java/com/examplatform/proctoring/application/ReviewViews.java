package com.examplatform.proctoring.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Review queue and case payloads (PRD REV-2, REV-3, RES-3; ARCHITECTURE §6.2 proctoring). */
public final class ReviewViews {

    private ReviewViews() {
    }

    public record CaseSummary(UUID caseId, UUID attemptId, UUID examId, String examTitle, String candidateName,
                              String candidateExternalId, String status, String band, int flagCount, int score,
                              Instant submittedAt, UUID claimedBy, boolean escalated, String outcome) {
    }

    public record FlagView(UUID id, String code, String severity, int weight, String source, Instant clientTime,
                           Instant receivedAt, long durationMs, int occurrences, JsonNode details,
                           boolean evidenceMissing, boolean dismissed, UUID dismissedBy, String dismissedReason) {
    }

    public record NoteView(UUID id, UUID authorId, String kind, String body, Instant at) {
    }

    /** REV-3 case view. Evidence thumbnails and proctor notes join with live proctoring. */
    public record CaseDetail(CaseSummary summary, String attemptState, Instant claimedAt, Instant resolvedAt,
                             UUID resolvedBy, String outcomeNote, List<FlagView> flags, List<NoteView> notes) {
        public CaseDetail {
            flags = List.copyOf(flags);
            notes = List.copyOf(notes);
        }
    }

    /** RES-3: flag summary and review progress of an exam. */
    public record FlagSummary(UUID examId, List<CodeCount> flagsByCode, Map<String, Long> casesByStatus,
                              Map<String, Long> attemptsByBand) {
        public FlagSummary {
            flagsByCode = List.copyOf(flagsByCode);
            casesByStatus = Map.copyOf(casesByStatus);
            attemptsByBand = Map.copyOf(attemptsByBand);
        }
    }

    public record CodeCount(String code, long flags, long occurrences) {
    }
}
