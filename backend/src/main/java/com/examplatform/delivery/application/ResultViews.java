package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.answer.AnswerPayload;
import com.examplatform.delivery.domain.exam.ResultVisibility;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Results payloads (PRD GRD-5/6, RES-2/3, SAV-5; ARCHITECTURE §6.2). */
public final class ResultViews {

    private ResultViews() {
    }

    // ---- examiner ----------------------------------------------------------------------------------------

    public record RegradeResult(UUID overrideId, int affectedAttempts, int regraded) {
    }

    public record LateAnswerView(UUID id, UUID attemptId, UUID userId, String itemKey, long clientSeq,
                                 AnswerPayload payload, Instant receivedAt, String decision, UUID decidedBy,
                                 Instant decidedAt) {
    }

    public record ScoreStats(int graded, BigDecimal mean, BigDecimal median, BigDecimal min, BigDecimal max,
                             BigDecimal maxPossible, List<Integer> histogramByTenPercent) {
        public ScoreStats {
            histogramByTenPercent = List.copyOf(histogramByTenPercent);
        }
    }

    /**
     * RES-3 per question as served through a paper item: difficulty index p (mean fraction of marks, 0..1) and
     * discrimination D = p(upper 27 %) − p(lower 27 %) by total score; {@code null} when too few attempts.
     */
    public record ItemStats(UUID paperItemId, UUID questionVersionId, int responses, BigDecimal difficulty,
                            BigDecimal discrimination) {
    }

    /** RES-3. Flag summary and review progress come from proctoring with the review queue (M8). */
    public record Dashboard(UUID examId, String examStatus, Map<String, Long> attemptsByState, long absent,
                            long withheld, long invalidated, ScoreStats scores, List<ItemStats> items) {
        public Dashboard {
            attemptsByState = Map.copyOf(attemptsByState);
            items = List.copyOf(items);
        }
    }

    public record HistoryEntry(BigDecimal oldTotal, BigDecimal newTotal, String reason, UUID actorId, Instant at) {
    }

    // ---- candidate (RES-2) -------------------------------------------------------------------------------

    public enum ResultStatus {
        RELEASED,
        UNDER_REVIEW,
        INVALIDATED
    }

    public record SectionScore(int ordinal, String title, BigDecimal awarded, BigDecimal max) {
    }

    /**
     * FULL_REVIEW item: the question as the candidate saw it, their answer and the score. Correct answers are not
     * included: CLAUDE.md invariant 2 forbids them in student-facing responses (open question to the product owner).
     */
    public record ReviewedItem(int section, String itemKey, String type, String stem, List<AttemptViews.Option> options,
                               AnswerPayload answer, BigDecimal awarded, BigDecimal max, String explanation) {
        public ReviewedItem {
            options = List.copyOf(options);
        }
    }

    public record MyResult(UUID attemptId, UUID examId, String examTitle, ResultStatus status,
                           ResultVisibility visibility, BigDecimal total, BigDecimal max, Instant submittedAt,
                           String receiptId, List<SectionScore> sections, List<ReviewedItem> items) {
        public MyResult {
            sections = List.copyOf(sections);
            items = List.copyOf(items);
        }
    }
}
