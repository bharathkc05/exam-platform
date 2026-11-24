package com.examplatform.assessment.application;

import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.api.StudentQuestionView;
import com.examplatform.assessment.domain.question.McqPayload;
import com.examplatform.assessment.domain.question.Question;
import com.examplatform.assessment.domain.question.QuestionContent;
import com.examplatform.assessment.domain.question.QuestionInvalidException;
import com.examplatform.assessment.domain.validation.ValidationResult;
import com.examplatform.assessment.domain.validation.ValidatorRegistry;
import com.examplatform.assessment.persistence.AssessmentQueries;
import com.examplatform.assessment.persistence.QuestionRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.PageDto;
import com.examplatform.shared.web.RequestOrigin;
import com.examplatform.shared.web.ValidationFailedException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Versioned question authoring (PRD QB-1, QB-3, QB-4, QB-7). */
@Service
public class QuestionService {

    public record QuestionSummary(UUID id, UUID lineageId, int versionNo, QuestionType type, QuestionStatus status,
                                  boolean current, String stemPreview, String difficulty, List<String> tags,
                                  Instant createdAt) {
    }

    /** A new draft, or the lineage's existing draft when one is already open. */
    public record DraftResult(QuestionView question, boolean created) {
    }

    /** PRD QB-7: the question as a candidate would see it, with the option order this seed produces. */
    public record Preview(StudentQuestionView view, List<String> optionOrder, long seed) {
    }

    private static final int STEM_PREVIEW = 200;

    private final QuestionRepository questions;
    private final AssessmentQueries queries;
    private final BankService banks;
    private final ValidatorRegistry validators;
    private final AssessmentAudit audit;
    private final UuidV7 ids;
    private final Clock clock;

    QuestionService(QuestionRepository questions, AssessmentQueries queries, BankService banks,
                    ValidatorRegistry validators, AssessmentAudit audit, UuidV7 ids, Clock clock) {
        this.questions = questions;
        this.queries = queries;
        this.banks = banks;
        this.validators = validators;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /** PRD QB-1/QB-3: a new question as DRAFT version 1, validated on save. */
    @Transactional
    public QuestionView createDraft(CurrentUser actor, UUID bankId, QuestionInput input) {
        banks.requireOwned(bankId, actor);
        QuestionContent content = validated(AssessmentMapping.toContent(input));
        Question question = Question.newDraft(ids.next(), bankId, content, actor.userId(), clock.instant());
        questions.save(question);
        return AssessmentMapping.toView(question);
    }

    /** DRAFT versions only; published versions are immutable (PRD QB-4, invariant 5). */
    @Transactional
    public QuestionView updateDraft(CurrentUser actor, UUID questionId, QuestionInput input) {
        Question question = find(questionId);
        banks.requireOwned(question.bankId(), actor);
        requireDraft(question);
        question.editDraft(validated(AssessmentMapping.toContent(input)));
        return AssessmentMapping.toView(question);
    }

    /** PRD QB-4: validates, freezes the version and makes it the lineage's current version. Audited (AUD-1). */
    @Transactional
    public QuestionView publish(CurrentUser actor, UUID questionId, RequestOrigin origin) {
        Question question = find(questionId);
        banks.requireOwned(question.bankId(), actor);
        requireDraft(question);
        questions.clearCurrent(question.lineageId());
        try {
            question.publish(validators, clock.instant());
        } catch (QuestionInvalidException e) {
            throw invalid(e.result());
        }
        audit.byUser(actor, AssessmentAudit.QUESTION_PUBLISHED, AssessmentAudit.QUESTION, question.id(), origin,
                Map.of("lineageId", question.lineageId().toString(), "versionNo", question.versionNo(),
                        "type", question.type().name()));
        return AssessmentMapping.toView(question);
    }

    /** PRD QB-4: editing a published question starts version n+1 as a DRAFT; an open draft is returned as is. */
    @Transactional
    public DraftResult newDraftVersion(CurrentUser actor, UUID lineageId) {
        Question latest = questions.findFirstByLineageIdOrderByVersionNoDesc(lineageId)
                .orElseThrow(() -> ApiException.notFound("Question not found"));
        banks.requireOwned(latest.bankId(), actor);
        if (latest.status() == QuestionStatus.DRAFT) {
            return new DraftResult(AssessmentMapping.toView(latest), false);
        }
        Question draft = latest.nextDraftVersion(ids.next(), latest.versionNo() + 1, actor.userId(), clock.instant());
        questions.save(draft);
        return new DraftResult(AssessmentMapping.toView(draft), true);
    }

    /** PRD QB-4: hidden from new papers and pools; papers already using it keep it. */
    @Transactional
    public QuestionView archive(CurrentUser actor, UUID questionId, RequestOrigin origin) {
        Question question = find(questionId);
        banks.requireOwned(question.bankId(), actor);
        if (question.status() != QuestionStatus.PUBLISHED) {
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION,
                    "Only published questions can be archived", question.status().name());
        }
        question.archive();
        audit.byUser(actor, AssessmentAudit.QUESTION_ARCHIVED, AssessmentAudit.QUESTION, question.id(), origin,
                Map.of("lineageId", question.lineageId().toString(), "versionNo", question.versionNo()));
        return AssessmentMapping.toView(question);
    }

    @Transactional(readOnly = true)
    public QuestionView get(UUID questionId) {
        return AssessmentMapping.toView(find(questionId));
    }

    @Transactional(readOnly = true)
    public List<QuestionView> versions(UUID lineageId) {
        List<QuestionView> versions = questions.findAllByLineageIdOrderByVersionNoAsc(lineageId).stream()
                .map(AssessmentMapping::toView).toList();
        if (versions.isEmpty()) {
            throw ApiException.notFound("Question not found");
        }
        return versions;
    }

    @Transactional(readOnly = true)
    public PageDto<QuestionSummary> list(UUID bankId, QuestionStatus status, QuestionType type, String tag,
                                         Boolean currentOnly, String search, String cursor, Integer limit) {
        banks.find(bankId);
        int pageSize = PageDto.clampLimit(limit, 50);
        List<QuestionSummary> rows = queries.listQuestions(bankId, status, type, tag, currentOnly, search,
                        parseCursor(cursor), pageSize + 1).stream()
                .map(r -> new QuestionSummary(r.id(), r.lineageId(), r.versionNo(), r.type(), r.status(), r.current(),
                        r.stem().length() > STEM_PREVIEW ? r.stem().substring(0, STEM_PREVIEW) + "…" : r.stem(),
                        r.difficulty().name(), r.tags(), r.createdAt()))
                .toList();
        boolean more = rows.size() > pageSize;
        List<QuestionSummary> page = more ? rows.subList(0, pageSize) : rows;
        return new PageDto<>(page, more ? page.getLast().id().toString() : null);
    }

    /** PRD QB-7: candidate rendering, including the option shuffle a given seed produces. */
    @Transactional(readOnly = true)
    public Preview preview(UUID questionId, Long seed) {
        Question question = find(questionId);
        long effectiveSeed = seed == null ? 0L : seed;
        List<String> order = List.of();
        if (question.payload() instanceof McqPayload mcq) {
            List<String> options = new ArrayList<>(mcq.optionIds());
            Collections.shuffle(options, new Random(effectiveSeed));
            order = options;
        }
        return new Preview(AssessmentMapping.toStudentView(question), order, effectiveSeed);
    }

    private QuestionContent validated(QuestionContent content) {
        ValidationResult result = validators.validate(content);
        if (!result.valid()) {
            throw invalid(result);
        }
        return content;
    }

    private Question find(UUID questionId) {
        return questions.findById(questionId).orElseThrow(() -> ApiException.notFound("Question not found"));
    }

    private static void requireDraft(Question question) {
        if (question.status() != QuestionStatus.DRAFT) {
            throw ApiException.conflict(ErrorCodes.QUESTION_NOT_DRAFT,
                    "Published versions are immutable; create a new draft version instead", question.status().name());
        }
    }

    static ValidationFailedException invalid(ValidationResult result) {
        return new ValidationFailedException("Question is invalid", result.violations().stream()
                .map(v -> new ValidationFailedException.FieldError(v.path(), v.message())).toList());
    }

    private static UUID parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(cursor);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Invalid cursor");
        }
    }
}
