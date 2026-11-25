package com.examplatform.assessment.domain.grading;

import com.examplatform.assessment.api.Answer;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.assessment.domain.question.QuestionPayload;

/** Per-type grading (ARCHITECTURE §3.2, PRD GRD-2). Implementations are pure and receive an answered item only. */
interface GradingStrategy<P extends QuestionPayload, A extends Answer> {

    GradeResult grade(P payload, A answer, ScoringRuleDto rule);
}
