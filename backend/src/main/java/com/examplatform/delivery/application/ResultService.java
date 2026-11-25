package com.examplatform.delivery.application;

import com.examplatform.assessment.api.GradingFacade;
import com.examplatform.assessment.api.OverrideRejectedException;
import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.delivery.domain.answer.AnswerPayload;
import com.examplatform.delivery.domain.answer.AnswerRules;
import com.examplatform.delivery.domain.attempt.AttemptState;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.domain.exam.ExamRuleViolation;
import com.examplatform.delivery.domain.exam.ExamStatus;
import com.examplatform.delivery.domain.exam.ResultReleaseMode;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.delivery.persistence.AttemptSnapshotDao;
import com.examplatform.delivery.persistence.ScoreDao;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.identity.api.UserSummary;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import com.examplatform.shared.web.ValidationFailedException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Examiner results (PRD GRD-6, RES-1, RES-3, RES-4, SAV-5): regrades through exam-scoped overrides, manual release
 * and archive, late-answer decisions, the exam dashboard and the CSV export. Owners only (ADMIN may read).
 */
@Service
public class ResultService {

    static final String LATE_ACCEPTED = "LATE_ANSWER_ACCEPTED";
    private static final Set<ExamStatus> REGRADABLE = EnumSet.of(ExamStatus.SCHEDULED, ExamStatus.OPEN,
            ExamStatus.CLOSED, ExamStatus.RESULTS_RELEASED);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** GRD-6 request body. {@code payloadOverride} uses the authoring payload shape. */
    public record RegradeInput(UUID paperItemId, UUID questionId, JsonNode payloadOverride, ScoringRuleDto ruleOverride,
                               String reason) {
    }

    private final ExamService exams;
    private final AttemptRepository attempts;
    private final AttemptSnapshotDao snapshotDao;
    private final ScoreDao scores;
    private final SnapshotStore store;
    private final GradingFacade grading;
    private final GradingOrchestrator orchestrator;
    private final DeliveryEvents examEvents;
    private final AttemptEvents attemptEvents;
    private final IdentityFacade identity;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final Clock clock;

    ResultService(ExamService exams, AttemptRepository attempts, AttemptSnapshotDao snapshotDao, ScoreDao scores,
                  SnapshotStore store, GradingFacade grading, GradingOrchestrator orchestrator, DeliveryEvents examEvents,
                  AttemptEvents attemptEvents, IdentityFacade identity, TransactionTemplate tx, JsonMapper json,
                  Clock clock) {
        this.exams = exams;
        this.attempts = attempts;
        this.snapshotDao = snapshotDao;
        this.scores = scores;
        this.store = store;
        this.grading = grading;
        this.orchestrator = orchestrator;
        this.examEvents = examEvents;
        this.attemptEvents = attemptEvents;
        this.identity = identity;
        this.tx = tx;
        this.json = json;
        this.clock = clock;
    }

    // ---- regrade (GRD-6) ---------------------------------------------------------------------------------

    /** Creates the override, then re-scores every GRADED attempt that was served this question by this item. */
    public ResultViews.RegradeResult regrade(CurrentUser actor, UUID examId, RegradeInput input, RequestOrigin origin) {
        if (input.reason() == null || input.reason().isBlank()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "A reason is required");
        }
        UUID overrideId = tx.execute(s -> {
            Exam exam = exams.requireOwned(examId, actor);
            if (!REGRADABLE.contains(exam.status())) {
                throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, "This exam cannot be regraded",
                        exam.status().name());
            }
            UUID id;
            try {
                id = grading.createOverride(new GradingFacade.OverrideRequest(examId, exam.paperId(), input.paperItemId(),
                        input.questionId(), input.payloadOverride(), input.ruleOverride(), input.reason(), actor.userId()));
            } catch (OverrideRejectedException e) {
                throw new ValidationFailedException(HttpStatus.BAD_REQUEST, ErrorCodes.OVERRIDE_REJECTED,
                        "The override does not fit this exam's paper", e.problems().stream()
                                .map(p -> new ValidationFailedException.FieldError("override", p)).toList());
            }
            examEvents.audit(actor, DeliveryEvents.REGRADE_REQUESTED, exam, origin, Map.of(
                    "overrideId", id.toString(), "paperItemId", input.paperItemId().toString(),
                    "questionId", input.questionId().toString(), "reason", input.reason().strip()));
            return id;
        });
        List<UUID> affected = scores.gradedAttemptsServing(examId, input.paperItemId(), input.questionId());
        int regraded = 0;
        for (UUID attemptId : affected) {
            Boolean done = tx.execute(s -> attempts.lockForGrading(attemptId)
                    .filter(a -> a.state() == AttemptState.GRADED)
                    .map(a -> {
                        orchestrator.regrade(a, actor.userId(), input.reason().strip(), clock.instant());
                        return true;
                    }).orElse(false));
            if (Boolean.TRUE.equals(done)) {
                regraded++;
            }
        }
        return new ResultViews.RegradeResult(overrideId, affected.size(), regraded);
    }

    public List<ResultViews.HistoryEntry> history(CurrentUser actor, UUID examId, UUID attemptId) {
        return tx.execute(s -> {
            exams.requireAccess(examId, actor);
            requireAttemptOf(examId, attemptId);
            return scores.history(attemptId).stream()
                    .map(h -> new ResultViews.HistoryEntry(h.oldTotal(), h.newTotal(), h.reason(), h.actorId(), h.at()))
                    .toList();
        });
    }

    // ---- release and archive (RES-1, §7.2) ---------------------------------------------------------------

    public ExamViews.ExamView release(CurrentUser actor, UUID examId, RequestOrigin origin) {
        return tx.execute(s -> {
            Exam exam = exams.requireOwned(examId, actor);
            if (exam.releaseMode() != ResultReleaseMode.MANUAL) {
                throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION,
                        "This exam releases results automatically (" + exam.releaseMode() + ")", exam.status().name());
            }
            transition(exam, () -> exam.release(clock.instant()));
            examEvents.publishPending(exam);
            examEvents.audit(actor, DeliveryEvents.RESULTS_RELEASED, exam, origin, Map.of("mode", "MANUAL"));
            return exams.view(exam);
        });
    }

    public ExamViews.ExamView archive(CurrentUser actor, UUID examId, RequestOrigin origin) {
        return tx.execute(s -> {
            Exam exam = exams.requireOwned(examId, actor);
            transition(exam, () -> exam.archive(clock.instant()));
            examEvents.publishPending(exam);
            examEvents.audit(actor, DeliveryEvents.EXAM_ARCHIVED, exam, origin, Map.of());
            return exams.view(exam);
        });
    }

    // ---- late answers (SAV-5) ----------------------------------------------------------------------------

    public List<ResultViews.LateAnswerView> lateAnswers(CurrentUser actor, UUID examId) {
        return tx.execute(s -> {
            exams.requireAccess(examId, actor);
            return scores.lateAnswers(examId).stream().map(this::lateView).toList();
        });
    }

    /** ACCEPTED applies the late answer when it is newer than the stored one and re-scores a GRADED attempt. */
    public ResultViews.LateAnswerView decideLate(CurrentUser actor, UUID attemptId, UUID lateId, boolean accept,
                                                 RequestOrigin origin) {
        return tx.execute(s -> {
            ScoreDao.LateAnswer late = scores.lateAnswer(lateId).filter(l -> l.attemptId().equals(attemptId))
                    .orElseThrow(() -> ApiException.notFound("Late answer not found"));
            ExamAttempt attempt = attempts.lockForGrading(attemptId)
                    .orElseThrow(() -> ApiException.conflict(ErrorCodes.CONCURRENT_MODIFICATION,
                            "The attempt is being graded; retry in a moment", null));
            Exam exam = exams.requireOwned(attempt.examId(), actor);
            Instant now = clock.instant();
            if (!scores.decideLate(lateId, accept ? "ACCEPTED" : "IGNORED", actor.userId(), now)) {
                throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, "This late answer was already decided",
                        late.decision());
            }
            boolean applied = false;
            if (accept) {
                SnapshotContent.Item item = store.snapshot(attemptId).flatMap(c -> c.item(late.itemKey())).orElseThrow();
                AnswerPayload payload = json.readValue(late.payload(), AnswerPayload.class);
                int blanks = item.type() == QuestionType.FILL_BLANK
                        ? store.questionView(item.questionVersionId()).blankCount() : 0;
                applied = scores.applyAcceptedLateAnswer(attemptId, late.itemKey(), item.paperItemId(),
                        late.clientSeq(), late.payload(), AnswerRules.validate(item, blanks, payload), now);
                if (applied && attempt.state() == AttemptState.GRADED) {
                    orchestrator.regrade(attempt, actor.userId(), LATE_ACCEPTED, now);
                }
            }
            examEvents.audit(actor, DeliveryEvents.LATE_ANSWER_DECIDED, exam, origin, Map.of(
                    "attemptId", attemptId.toString(), "lateId", lateId.toString(),
                    "decision", accept ? "ACCEPTED" : "IGNORED", "applied", applied));
            return lateView(scores.lateAnswer(lateId).orElseThrow());
        });
    }

    // ---- dashboard (RES-3) -------------------------------------------------------------------------------

    public ResultViews.Dashboard dashboard(CurrentUser actor, UUID examId) {
        return tx.execute(s -> {
            Exam exam = exams.requireAccess(examId, actor);
            List<ScoreDao.AttemptScoreRow> rows = scores.attemptScores(examId);
            Map<String, Long> byState = new TreeMap<>(rows.stream()
                    .collect(Collectors.groupingBy(ScoreDao.AttemptScoreRow::status, Collectors.counting())));
            boolean entryClosed = clock.instant().isAfter(exam.window().entryClosesAt());
            long absent = entryClosed ? rows.stream().filter(r -> r.status().equals("NOT_STARTED")
                    || r.status().equals("READY")).count() : 0;
            List<ScoreDao.AttemptScoreRow> graded = rows.stream()
                    .filter(r -> r.status().equals("GRADED") && !r.invalidated() && r.totalScore() != null).toList();
            Map<UUID, Map<String, ItemRef>> refs = itemRefs(examId);
            List<ScoreDao.ExamItemScore> items = scores.examItemScores(examId);
            Map<UUID, BigDecimal> maxByAttempt = items.stream().collect(Collectors.groupingBy(
                    ScoreDao.ExamItemScore::attemptId, Collectors.reducing(BigDecimal.ZERO,
                            ScoreDao.ExamItemScore::maxMarks, BigDecimal::add)));
            return new ResultViews.Dashboard(examId, exam.status().name(), byState, absent,
                    rows.stream().filter(ScoreDao.AttemptScoreRow::reviewHold).count(),
                    rows.stream().filter(ScoreDao.AttemptScoreRow::invalidated).count(),
                    stats(graded, maxByAttempt), itemStats(graded, items, refs));
        });
    }

    private record ItemRef(UUID paperItemId, UUID questionVersionId, int section) {
    }

    private Map<UUID, Map<String, ItemRef>> itemRefs(UUID examId) {
        Map<UUID, Map<String, ItemRef>> refs = new HashMap<>();
        for (AttemptSnapshotDao.SnapshotRow row : snapshotDao.snapshotsForExam(examId)) {
            SnapshotContent content = json.readValue(row.content(), SnapshotContent.class);
            Map<String, ItemRef> byKey = new HashMap<>();
            content.sections().forEach(section -> section.items().forEach(item -> byKey.put(item.itemKey(),
                    new ItemRef(item.paperItemId(), item.questionVersionId(), section.ordinal()))));
            refs.put(row.attemptId(), byKey);
        }
        return refs;
    }

    private static ResultViews.ScoreStats stats(List<ScoreDao.AttemptScoreRow> graded, Map<UUID, BigDecimal> maxByAttempt) {
        List<BigDecimal> totals = graded.stream().map(ScoreDao.AttemptScoreRow::totalScore).sorted().toList();
        int[] histogram = new int[10];
        for (ScoreDao.AttemptScoreRow row : graded) {
            BigDecimal max = maxByAttempt.getOrDefault(row.attemptId(), BigDecimal.ZERO);
            int bucket = max.signum() <= 0 ? 0 : row.totalScore().multiply(BigDecimal.TEN)
                    .divide(max, 0, RoundingMode.FLOOR).intValue();
            histogram[Math.max(0, Math.min(9, bucket))]++;
        }
        BigDecimal maxPossible = maxByAttempt.values().stream().max(Comparator.naturalOrder()).orElse(BigDecimal.ZERO);
        if (totals.isEmpty()) {
            return new ResultViews.ScoreStats(0, null, null, null, null, maxPossible, toList(histogram));
        }
        BigDecimal sum = totals.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        int n = totals.size();
        BigDecimal median = n % 2 == 1 ? totals.get(n / 2)
                : totals.get(n / 2 - 1).add(totals.get(n / 2)).divide(BigDecimal.TWO, 2, RoundingMode.HALF_UP);
        return new ResultViews.ScoreStats(n, sum.divide(BigDecimal.valueOf(n), 2, RoundingMode.HALF_UP),
                median.setScale(2, RoundingMode.HALF_UP), totals.getFirst(), totals.getLast(), maxPossible,
                toList(histogram));
    }

    /**
     * Difficulty p = mean of (awarded/max, floored at 0); discrimination D = p(upper 27 %) − p(lower 27 %), groups taken
     * by total score among attempts that received the question (RES-3).
     */
    private static List<ResultViews.ItemStats> itemStats(List<ScoreDao.AttemptScoreRow> graded,
                                                         List<ScoreDao.ExamItemScore> items,
                                                         Map<UUID, Map<String, ItemRef>> refs) {
        Map<UUID, BigDecimal> totals = graded.stream().collect(Collectors.toMap(ScoreDao.AttemptScoreRow::attemptId,
                ScoreDao.AttemptScoreRow::totalScore));
        Map<List<UUID>, Map<UUID, BigDecimal>> fractions = new LinkedHashMap<>();
        for (ScoreDao.ExamItemScore score : items) {
            ItemRef ref = refs.getOrDefault(score.attemptId(), Map.of()).get(score.itemKey());
            if (ref == null || !totals.containsKey(score.attemptId()) || score.maxMarks().signum() <= 0) {
                continue;
            }
            BigDecimal fraction = score.awarded().max(BigDecimal.ZERO).divide(score.maxMarks(), 4, RoundingMode.HALF_UP);
            fractions.computeIfAbsent(List.of(ref.paperItemId(), ref.questionVersionId()), k -> new HashMap<>())
                    .put(score.attemptId(), fraction);
        }
        List<ResultViews.ItemStats> stats = new ArrayList<>();
        fractions.forEach((key, byAttempt) -> {
            List<UUID> ranked = byAttempt.keySet().stream()
                    .sorted(Comparator.comparing((UUID id) -> totals.get(id)).reversed()).toList();
            int group = (int) Math.floor(ranked.size() * 0.27);
            BigDecimal discrimination = group == 0 ? null
                    : mean(ranked.subList(0, group), byAttempt).subtract(
                            mean(ranked.subList(ranked.size() - group, ranked.size()), byAttempt));
            stats.add(new ResultViews.ItemStats(key.get(0), key.get(1), byAttempt.size(),
                    mean(ranked, byAttempt), discrimination == null ? null : discrimination.setScale(2, RoundingMode.HALF_UP)));
        });
        return stats;
    }

    private static BigDecimal mean(List<UUID> ids, Map<UUID, BigDecimal> values) {
        return ids.stream().map(values::get).reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(ids.size()), 2, RoundingMode.HALF_UP);
    }

    // ---- CSV export (RES-4) ------------------------------------------------------------------------------

    /** One row per candidate; invalidated attempts are excluded unless asked for; withheld ones are marked. */
    public String exportCsv(CurrentUser actor, UUID examId, boolean includeInvalidated, RequestOrigin origin) {
        return tx.execute(s -> {
            Exam exam = exams.requireAccess(examId, actor);
            List<ScoreDao.AttemptScoreRow> rows = scores.attemptScores(examId).stream()
                    .filter(r -> includeInvalidated || !r.invalidated()).toList();
            Map<UUID, UserSummary> users = identity.summaries(rows.stream().map(ScoreDao.AttemptScoreRow::userId).toList())
                    .stream().collect(Collectors.toMap(UserSummary::id, Function.identity()));
            Map<UUID, Map<String, ItemRef>> refs = itemRefs(examId);
            Map<UUID, List<ScoreDao.ExamItemScore>> itemsByAttempt = scores.examItemScores(examId).stream()
                    .collect(Collectors.groupingBy(ScoreDao.ExamItemScore::attemptId));
            int sections = refs.values().stream().flatMap(m -> m.values().stream()).mapToInt(ItemRef::section).max().orElse(0);

            StringBuilder csv = new StringBuilder("candidate_name,external_id,result_status,attempt_status,total,max,percent");
            for (int i = 1; i <= sections; i++) {
                csv.append(",section_").append(i);
            }
            csv.append(",submitted_at,receipt_id\n");
            boolean entryClosed = clock.instant().isAfter(exam.window().entryClosesAt());
            for (ScoreDao.AttemptScoreRow row : rows) {
                UserSummary user = users.get(row.userId());
                List<ScoreDao.ExamItemScore> items = itemsByAttempt.getOrDefault(row.attemptId(), List.of());
                BigDecimal max = items.stream().map(ScoreDao.ExamItemScore::maxMarks).reduce(BigDecimal.ZERO, BigDecimal::add);
                boolean graded = row.status().equals("GRADED") && row.totalScore() != null;
                String resultStatus = row.invalidated() ? "INVALIDATED" : row.reviewHold() ? "WITHHELD"
                        : entryClosed && (row.status().equals("NOT_STARTED") || row.status().equals("READY")) ? "ABSENT"
                        : graded ? "GRADED" : "PENDING";
                csv.append(cell(user == null ? "" : user.fullName())).append(',')
                        .append(cell(user == null || user.externalId() == null ? "" : user.externalId())).append(',')
                        .append(resultStatus).append(',').append(row.status()).append(',')
                        .append(graded ? row.totalScore().toPlainString() : "").append(',')
                        .append(graded ? max.toPlainString() : "").append(',')
                        .append(graded && max.signum() > 0
                                ? row.totalScore().multiply(HUNDRED).divide(max, 2, RoundingMode.HALF_UP).toPlainString() : "");
                Map<Integer, BigDecimal> bySection = new HashMap<>();
                Map<String, ItemRef> attemptRefs = refs.getOrDefault(row.attemptId(), Map.of());
                items.forEach(i -> {
                    ItemRef ref = attemptRefs.get(i.itemKey());
                    if (ref != null) {
                        bySection.merge(ref.section(), i.awarded(), BigDecimal::add);
                    }
                });
                for (int i = 1; i <= sections; i++) {
                    csv.append(',').append(graded && bySection.containsKey(i) ? bySection.get(i).toPlainString() : "");
                }
                csv.append(',').append(row.submittedAt() == null ? "" : row.submittedAt().toString())
                        .append(',').append(row.receiptId() == null ? "" : row.receiptId()).append('\n');
            }
            examEvents.audit(actor, DeliveryEvents.RESULTS_EXPORTED, exam, origin,
                    Map.of("rows", rows.size(), "includeInvalidated", includeInvalidated));
            return csv.toString();
        });
    }

    /** RFC 4180 quoting plus a guard against spreadsheet formula injection. */
    static String cell(String value) {
        String safe = !value.isEmpty() && "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
        return safe.contains(",") || safe.contains("\"") || safe.contains("\n")
                ? "\"" + safe.replace("\"", "\"\"") + "\"" : safe;
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private ResultViews.LateAnswerView lateView(ScoreDao.LateAnswer l) {
        return new ResultViews.LateAnswerView(l.id(), l.attemptId(), l.userId(), l.itemKey(), l.clientSeq(),
                json.readValue(l.payload(), AnswerPayload.class), l.receivedAt(), l.decision(), l.decidedBy(), l.decidedAt());
    }

    private void requireAttemptOf(UUID examId, UUID attemptId) {
        attempts.findById(attemptId).filter(a -> a.examId().equals(examId))
                .orElseThrow(() -> ApiException.notFound("Attempt not found"));
    }

    private static void transition(Exam exam, Runnable change) {
        try {
            change.run();
        } catch (ExamRuleViolation e) {
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, e.getMessage(), exam.status().name());
        }
    }

    private static List<Integer> toList(int[] values) {
        List<Integer> list = new ArrayList<>(values.length);
        for (int v : values) {
            list.add(v);
        }
        return list;
    }
}
