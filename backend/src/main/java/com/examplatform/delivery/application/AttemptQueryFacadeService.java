package com.examplatform.delivery.application;

import com.examplatform.delivery.api.AttemptContext;
import com.examplatform.delivery.api.AttemptQueryFacade;
import com.examplatform.delivery.domain.attempt.AttemptState;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.delivery.persistence.ScoreDao;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AttemptQueryFacadeService implements AttemptQueryFacade {

    private final AttemptRepository attempts;
    private final ExamRepository exams;
    private final ScoreDao scores;

    AttemptQueryFacadeService(AttemptRepository attempts, ExamRepository exams, ScoreDao scores) {
        this.attempts = attempts;
        this.exams = exams;
        this.scores = scores;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AttemptContext> context(UUID attemptId) {
        return attempts.findById(attemptId).flatMap(attempt -> exams.findById(attempt.examId()).map(exam -> {
            Set<String> capabilities = exam.capabilities().values().stream().map(Enum::name)
                    .collect(Collectors.toSet());
            return new AttemptContext(attempt.id(), attempt.examId(), attempt.userId(), attempt.state().name(),
                    capabilities, attempt.submittedAt());
        }));
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserAttempt> attemptsOf(UUID userId) {
        return attempts.findByUserId(userId).stream()
                .flatMap(a -> exams.findById(a.examId()).map(e -> view(a, e)).stream())
                .sorted(Comparator.comparing(UserAttempt::examTitle))
                .toList();
    }

    /** The candidate's view of a result, as in {@link CandidateResultService} (PRD RES-1, GRD-7). */
    private UserAttempt view(ExamAttempt a, Exam e) {
        boolean started = a.state() != AttemptState.NOT_STARTED && a.state() != AttemptState.READY;
        String result;
        BigDecimal total = null;
        BigDecimal max = null;
        if (!e.resultsReleased()) {
            result = "NOT_RELEASED";
        } else if (a.invalidated()) {
            result = "INVALIDATED";
        } else if (a.reviewHold() || a.state() != AttemptState.GRADED) {
            result = started ? "UNDER_REVIEW" : "NOT_RELEASED";
        } else {
            result = "RELEASED";
            total = a.totalScore();
            max = scores.itemScores(a.id()).stream().map(ScoreDao.ItemScoreRow::maxMarks).reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        boolean settled = !started || result.equals("RELEASED") || result.equals("INVALIDATED");
        return new UserAttempt(a.id(), a.examId(), e.title(), a.state().name(), a.startedAt(), a.submittedAt(), result,
                total, max, settled);
    }
}
