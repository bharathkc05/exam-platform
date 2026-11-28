package com.examplatform.delivery.application;

import com.examplatform.assessment.api.QuestionType;
import com.examplatform.delivery.domain.answer.AnswerPayload;
import com.examplatform.delivery.domain.attempt.AttemptState;
import com.examplatform.delivery.domain.exam.ProctoringCapability;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Candidate-facing attempt payloads (ARCHITECTURE §6.2). None of them carries correctness, stable option IDs or
 * hidden data (invariant 2, PRD QB-6); option IDs are the per-attempt opaque ones (PRD SNP-4).
 */
public final class AttemptViews {

    private AttemptViews() {
    }

    public enum SectionStatus {
        LOCKED,
        CURRENT,
        UPCOMING
    }

    public record SectionSummary(int ordinal, String title, Integer durationSeconds, int itemCount,
                                 SectionStatus status) {
    }

    public record AckedAnswer(String itemKey, long clientSeq, AnswerPayload payload, boolean answered) {
    }

    /** PRD WMK-1: what the watermark shows; the IP is the server-observed one. */
    public record Watermark(String name, String externalId, String ip) {
    }

    /** PRD SPT-1/SPT-2, ACC-3. */
    public record Display(boolean spotlight, int spotlightRadiusPx, boolean accessibilityMode) {
    }

    /**
     * Rehydration state (PRD SAV-6, ATT-4): the client renders {@code deadline − (clientNow + offset)}, with the
     * offset measured from {@code serverTime}.
     */
    public record StateView(UUID attemptId, UUID examId, String examTitle, String instructions,
                               AttemptState state, Instant serverTime, Instant startedAt, Instant deadline, Instant sectionDeadline, int currentSection,
                               List<SectionSummary> sections, List<AckedAnswer> answers,
                               List<ProctoringCapability> capabilities, Display display, Watermark watermark,
                               String receiptId, Instant submittedAt) {
        public StateView {
            sections = List.copyOf(sections);
            answers = List.copyOf(answers);
            capabilities = List.copyOf(capabilities);
        }
    }

    public record Option(String id, String text) {
    }

    /** One item as rendered: options in this candidate's order with opaque IDs. */
    public record Item(String itemKey, QuestionType type, String stem, List<Option> options, int blankCount,
                       BigDecimal marks, BigDecimal negativeMarks) {
        public Item {
            options = List.copyOf(options);
        }
    }

    /** PRD ATT-3, ATT-7: the current section, or a locked one read-only. */
    public record Section(int ordinal, String title, String instructions, boolean readOnly, Instant sectionDeadline,
                          List<Item> items) {
        public Section {
            items = List.copyOf(items);
        }
    }

    /** {@code POST /start}: state plus the current section, so the first screen needs one round trip (PRD F1). */
    public record Started(StateView attempt, Section section) {
    }

    /** PRD ATT-9: the submission receipt. */
    public record Receipt(UUID attemptId, AttemptState state,
                          String receiptId, Instant submittedAt) {
    }

    /** PRD SAV-1: acknowledgment after commit. */
    public record SaveAck(String itemKey, long ackedSeq, Instant serverTime) {
    }

    /** ARCHITECTURE §6.3 {@code /user/queue/heartbeat-ack}. */
    public record HeartbeatAck(String clientInstanceId, long seq, boolean sessionValid, Instant serverTime,
                               AttemptState state, Instant deadline,
                               Instant sectionDeadline, int currentSection) {
    }

    // ---- system check (PRD §5.6) -------------------------------------------------------------------------

    public enum CheckStep {
        BROWSER,
        NETWORK,
        CLOCK,
        DISPLAYS,
        WEBCAM,
        SCREEN_SHARE,
        CONSENT,
        BASELINE,
        FULLSCREEN
    }

    public record Thresholds(int maxRttMs, int minDownlinkKbps, int minVideoWidth, int minVideoHeight,
                             int minBrowserMajor) {
    }

    public record ConsentNoticeView(String version, String text, String sha256, String latestDecision) {
    }

    /** PRD SYS-4: the honesty declaration shown on the details step. */
    public record DeclarationView(String version, String text) {
    }

    public record DeclarationRecorded(String version, String sha256) {
    }

    /** PRD SYS-5: one row of the pre-test "Test format" table; titles and counts only, never question content. */
    public record FormatSection(int ordinal, String title, int questions) {
    }

    /**
     * @param instructions the exam's own instructions (PRD SYS-5), or null
     * @param sections     the candidate's sections from their paper snapshot; empty until the snapshot exists
     */
    public record SystemCheckConfig(UUID attemptId, String examTitle,
                                    AttemptState state, Instant serverTime,
                                    Instant checkOpensAt, Instant checkClosesAt, Instant checkValidUntil,
                                    List<CheckStep> requiredSteps, Thresholds thresholds, ConsentNoticeView consent,
                                    String examOwnerContact, DeclarationView declaration, String instructions,
                                    List<FormatSection> sections) {
        public SystemCheckConfig {
            requiredSteps = List.copyOf(requiredSteps);
            sections = List.copyOf(sections);
        }

        SystemCheckConfig withSections(List<FormatSection> list) {
            return new SystemCheckConfig(attemptId, examTitle, state, serverTime, checkOpensAt, checkClosesAt,
                    checkValidUntil, requiredSteps, thresholds, consent, examOwnerContact, declaration, instructions,
                    list);
        }
    }

    public record StepOutcome(boolean passed, String reason) {
    }

    public record SystemCheckResult(boolean passed, Map<CheckStep, StepOutcome> steps,
                                    AttemptState state,
                                    Instant checkValidUntil) {
        public SystemCheckResult {
            steps = Map.copyOf(steps);
        }
    }

    public record ConsentRecorded(String version, String decision, String examOwnerContact) {
    }

    /** PRD §5.6 step 8, AD-13: a browser-direct upload policy; the image never transits the app server. */
    public record BaselineUpload(String url, String key, Map<String, String> fields, Instant expiresAt) {
        public BaselineUpload {
            fields = Map.copyOf(fields);
        }
    }
}
