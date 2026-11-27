package com.examplatform.delivery.application;

import com.examplatform.assessment.api.GradingFacade;
import com.examplatform.delivery.domain.answer.AnswerPayload;
import com.examplatform.delivery.domain.attempt.AttemptState;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.domain.exam.ResultVisibility;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.delivery.persistence.AttemptRuntimeDao;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.delivery.persistence.ScoreDao;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * A candidate's released result (PRD RES-1, RES-2, GRD-5, GRD-7): nothing before release; "Under review" while
 * withheld; "Invalidated" without a score; otherwise the total plus what the exam's visibility allows. Never carries
 * correct answers or stable option IDs (invariant 2).
 */
@Service
public class CandidateResultService {

    private final AttemptRepository attempts;
    private final ExamRepository exams;
    private final ScoreDao scores;
    private final AttemptRuntimeDao answers;
    private final SnapshotStore store;
    private final AttemptContent content;
    private final GradingFacade grading;
    private final JsonMapper json;

    CandidateResultService(AttemptRepository attempts, ExamRepository exams, ScoreDao scores, AttemptRuntimeDao answers,
                           SnapshotStore store, AttemptContent content, GradingFacade grading, JsonMapper json) {
        this.attempts = attempts;
        this.exams = exams;
        this.scores = scores;
        this.answers = answers;
        this.store = store;
        this.content = content;
        this.grading = grading;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public ResultViews.MyResult myResult(CurrentUser user, UUID attemptId) {
        ExamAttempt attempt = attempts.findById(attemptId).filter(a -> a.userId().equals(user.userId()))
                .orElseThrow(() -> ApiException.notFound("Result not found"));
        Exam exam = exams.findById(attempt.examId()).orElseThrow();
        if (!exam.resultsReleased()) {
            throw ApiException.conflict(ErrorCodes.RESULTS_NOT_RELEASED, "Results have not been released yet",
                    attempt.state().name());
        }
        ResultVisibility visibility = exam.visibility();
        if (attempt.invalidated()) {
            return result(exam, attempt, ResultViews.ResultStatus.INVALIDATED, null, null, List.of(), List.of());
        }
        if (attempt.reviewHold() || attempt.state() != AttemptState.GRADED) {
            return result(exam, attempt, ResultViews.ResultStatus.UNDER_REVIEW, null, null, List.of(), List.of());
        }
        List<ScoreDao.ItemScoreRow> itemScores = scores.itemScores(attemptId);
        BigDecimal max = itemScores.stream().map(ScoreDao.ItemScoreRow::maxMarks).reduce(BigDecimal.ZERO, BigDecimal::add);
        SnapshotContent snapshot = store.snapshot(attemptId).orElseThrow();
        Map<String, ScoreDao.ItemScoreRow> byKey = itemScores.stream()
                .collect(Collectors.toMap(ScoreDao.ItemScoreRow::itemKey, Function.identity()));

        List<ResultViews.SectionScore> sections = new ArrayList<>();
        if (visibility != ResultVisibility.SCORE_ONLY) {
            for (SnapshotContent.Section section : snapshot.sections()) {
                BigDecimal awarded = BigDecimal.ZERO;
                BigDecimal sectionMax = BigDecimal.ZERO;
                for (SnapshotContent.Item item : section.items()) {
                    ScoreDao.ItemScoreRow score = byKey.get(item.itemKey());
                    if (score != null) {
                        awarded = awarded.add(score.awarded());
                        sectionMax = sectionMax.add(score.maxMarks());
                    }
                }
                sections.add(new ResultViews.SectionScore(section.ordinal(), section.title(), awarded, sectionMax));
            }
        }
        List<ResultViews.ReviewedItem> items = visibility == ResultVisibility.FULL_REVIEW
                ? reviewed(attempt, snapshot, byKey) : List.of();
        return result(exam, attempt, ResultViews.ResultStatus.RELEASED, attempt.totalScore(), max, sections, items);
    }

    private List<ResultViews.ReviewedItem> reviewed(ExamAttempt attempt, SnapshotContent snapshot,
                                                    Map<String, ScoreDao.ItemScoreRow> byKey) {
        Map<String, AnswerPayload> given = new HashMap<>();
        answers.answers(attempt.id()).forEach(a -> given.put(a.itemKey(), json.readValue(a.payload(), AnswerPayload.class)));
        Map<String, ResultViews.CorrectAnswer> correct = correctAnswers(attempt.examId(), snapshot);
        List<ResultViews.ReviewedItem> items = new ArrayList<>();
        for (SnapshotContent.Section section : snapshot.sections()) {
            for (AttemptViews.Item item : content.section(section, attempt).items()) {
                ScoreDao.ItemScoreRow score = byKey.get(item.itemKey());
                items.add(new ResultViews.ReviewedItem(section.ordinal(), item.itemKey(), item.type().name(), item.stem(),
                        item.options(), given.get(item.itemKey()), correct.get(item.itemKey()),
                        score == null ? null : score.awarded(), score == null ? item.marks() : score.maxMarks(),
                        score == null ? null : score.explanation()));
            }
        }
        return items;
    }

    /** RES-2: keys from assessment (released results only), stable option IDs mapped to this candidate's opaque IDs. */
    private Map<String, ResultViews.CorrectAnswer> correctAnswers(UUID examId, SnapshotContent snapshot) {
        List<SnapshotContent.Item> delivered = snapshot.sections().stream().flatMap(s -> s.items().stream()).toList();
        Map<String, SnapshotContent.Item> byKey = delivered.stream()
                .collect(Collectors.toMap(SnapshotContent.Item::itemKey, Function.identity()));
        Map<String, ResultViews.CorrectAnswer> correct = new HashMap<>();
        for (GradingFacade.AnswerKey key : grading.releasedKeys(examId, delivered.stream()
                .map(i -> new GradingFacade.KeyRequest(i.itemKey(), i.paperItemId(), i.questionVersionId())).toList())) {
            SnapshotContent.Item item = byKey.get(key.itemKey());
            Map<String, String> stableToOpaque = item.opaqueToStable().entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getValue, Map.Entry::getKey));
            List<String> opaque = item.optionOrder().stream()
                    .filter(id -> key.correctOptionIds().contains(item.opaqueToStable().get(id))).toList();
            if (opaque.size() != key.correctOptionIds().stream().filter(stableToOpaque::containsKey).count()) {
                throw new IllegalStateException("Answer key does not match the delivered options of " + key.itemKey());
            }
            correct.put(key.itemKey(), new ResultViews.CorrectAnswer(opaque, key.trueFalse(), key.acceptedPerBlank()));
        }
        return correct;
    }

    private static ResultViews.MyResult result(Exam exam, ExamAttempt attempt, ResultViews.ResultStatus status,
                                               BigDecimal total, BigDecimal max, List<ResultViews.SectionScore> sections,
                                               List<ResultViews.ReviewedItem> items) {
        return new ResultViews.MyResult(attempt.id(), exam.id(), exam.title(), status, exam.visibility(), total, max,
                attempt.submittedAt(), attempt.receiptId(), sections, items);
    }
}
