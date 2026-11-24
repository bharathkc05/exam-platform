package com.examplatform.assessment.application;

import com.examplatform.assessment.api.QuestionContentFacade;
import com.examplatform.assessment.api.StudentQuestionView;
import com.examplatform.assessment.persistence.QuestionRepository;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Student-safe content for delivery's {@code qv:} cache (PRD QB-6; ARCHITECTURE §2.5, §5.3). */
@Service
@Transactional(readOnly = true)
class QuestionContentService implements QuestionContentFacade {

    private static final int MAX_IDS = 1_000;

    private final QuestionRepository questions;

    QuestionContentService(QuestionRepository questions) {
        this.questions = questions;
    }

    @Override
    public List<StudentQuestionView> studentViews(Collection<UUID> questionVersionIds) {
        if (questionVersionIds.size() > MAX_IDS) {
            throw new IllegalArgumentException("at most " + MAX_IDS + " question versions per call");
        }
        return questions.findAllById(Set.copyOf(questionVersionIds)).stream()
                .map(AssessmentMapping::toStudentView)
                .toList();
    }
}
