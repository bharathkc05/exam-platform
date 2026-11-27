package com.examplatform.delivery.application;

import com.examplatform.delivery.api.AttemptContext;
import com.examplatform.delivery.api.AttemptQueryFacade;
import com.examplatform.delivery.persistence.AttemptRepository;
import com.examplatform.delivery.persistence.ExamRepository;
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

    AttemptQueryFacadeService(AttemptRepository attempts, ExamRepository exams) {
        this.attempts = attempts;
        this.exams = exams;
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
}
