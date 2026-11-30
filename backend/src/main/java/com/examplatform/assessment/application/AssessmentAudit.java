package com.examplatform.assessment.application;

import com.examplatform.shared.auditing.AuditTrail;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Assessment's audit actions (PRD AUD-1 names "question publish"; the rest record authoring history). */
@Component
class AssessmentAudit {

    static final String BANK_CREATED = "BANK_CREATED";
    static final String QUESTION_PUBLISHED = "QUESTION_PUBLISHED";
    static final String QUESTION_ARCHIVED = "QUESTION_ARCHIVED";
    static final String QUESTIONS_IMPORTED = "QUESTIONS_IMPORTED";
    static final String PAPER_FROZEN = "PAPER_FROZEN";
    static final String BANK_ARCHIVED = "BANK_ARCHIVED";
    static final String BANK_RESTORED = "BANK_RESTORED";
    static final String BANK_DELETED = "BANK_DELETED";
    static final String PAPER_ARCHIVED = "PAPER_ARCHIVED";
    static final String PAPER_RESTORED = "PAPER_RESTORED";
    static final String PAPER_DELETED = "PAPER_DELETED";

    static final String BANK = "QuestionBank";
    static final String QUESTION = "Question";
    static final String PAPER = "ExamPaper";

    private final AuditTrail trail;

    AssessmentAudit(AuditTrail trail) {
        this.trail = trail;
    }

    void byUser(CurrentUser actor, String action, String targetType, UUID targetId, RequestOrigin origin,
                Map<String, Object> details) {
        trail.record(new AuditEvent(actor.userId(), actor.role().name(), action, targetType, targetId, null, null,
                origin.ip(), null, details));
    }

    void bySystem(String action, String targetType, UUID targetId, Map<String, Object> details) {
        trail.record(new AuditEvent(null, "SYSTEM", action, targetType, targetId, null, null, null, null, details));
    }
}
