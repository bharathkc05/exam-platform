package com.examplatform.assessment.application;

import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.domain.question.Question;
import com.examplatform.assessment.domain.question.QuestionBank;
import com.examplatform.assessment.domain.question.QuestionContent;
import com.examplatform.assessment.domain.validation.ValidationResult;
import com.examplatform.assessment.domain.validation.ValidatorRegistry;
import com.examplatform.assessment.persistence.QuestionRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import com.examplatform.shared.web.ValidationFailedException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bank import/export as JSON (PRD QB-5). The polymorphic payload is discriminated by {@code kind}. Export contains
 * the current published version of every question; import validates every item with its QuestionValidator and
 * is all-or-nothing.
 */
@Service
public class BankTransferService {

    public static final String FORMAT = "examplatform.bank";
    public static final int FORMAT_VERSION = 1;
    public static final int MAX_QUESTIONS = 2_000;

    public record BankDocument(String format, Integer version, Meta bank, List<QuestionInput> questions) {
        public BankDocument {
            questions = questions == null ? List.of() : List.copyOf(questions);
        }
    }

    public record Meta(String name, String description) {
    }

    public record ImportResult(int imported, boolean published, List<UUID> questionIds) {
        public ImportResult {
            questionIds = List.copyOf(questionIds);
        }
    }

    private final QuestionRepository questions;
    private final BankService banks;
    private final ValidatorRegistry validators;
    private final AssessmentAudit audit;
    private final UuidV7 ids;
    private final Clock clock;

    BankTransferService(QuestionRepository questions, BankService banks, ValidatorRegistry validators,
                        AssessmentAudit audit, UuidV7 ids, Clock clock) {
        this.questions = questions;
        this.banks = banks;
        this.validators = validators;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public BankDocument export(UUID bankId) {
        QuestionBank bank = banks.find(bankId);
        List<QuestionInput> exported = questions
                .findAllByBankIdAndStatusAndCurrentTrueOrderByCreatedAtAsc(bankId, QuestionStatus.PUBLISHED).stream()
                .map(q -> {
                    QuestionContent c = q.content();
                    return new QuestionInput(c.stem(), c.difficulty(), c.tags(), c.defaultMarks(),
                            AssessmentMapping.toDto(c.payload()));
                })
                .toList();
        return new BankDocument(FORMAT, FORMAT_VERSION, new Meta(bank.name(), bank.description()), exported);
    }

    /** Creates every question as a new DRAFT lineage, or PUBLISHED when {@code publish} is set. */
    @Transactional
    public ImportResult importInto(CurrentUser actor, UUID bankId, BankDocument document, boolean publish,
                                   RequestOrigin origin) {
        banks.requireOwned(bankId, actor);
        if (!FORMAT.equals(document.format()) || document.version() == null || document.version() != FORMAT_VERSION) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                    "Expected format '" + FORMAT + "' version " + FORMAT_VERSION);
        }
        if (document.questions().isEmpty() || document.questions().size() > MAX_QUESTIONS) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                    "An import holds 1 to " + MAX_QUESTIONS + " questions");
        }

        List<ValidationFailedException.FieldError> errors = new ArrayList<>();
        List<QuestionContent> contents = new ArrayList<>();
        for (int i = 0; i < document.questions().size(); i++) {
            String prefix = "questions[" + i + "].";
            try {
                QuestionContent content = AssessmentMapping.toContent(document.questions().get(i));
                ValidationResult result = validators.validate(content);
                result.violations().forEach(v ->
                        errors.add(new ValidationFailedException.FieldError(prefix + v.path(), v.message())));
                contents.add(content);
            } catch (ValidationFailedException e) {
                e.errors().forEach(err ->
                        errors.add(new ValidationFailedException.FieldError(prefix + err.field(), err.message())));
            }
        }
        if (!errors.isEmpty()) {
            throw new ValidationFailedException("Import rejected; nothing was imported", errors);
        }

        Instant now = clock.instant();
        List<Question> created = new ArrayList<>(contents.size());
        for (QuestionContent content : contents) {
            Question question = Question.newDraft(ids.next(), bankId, content, actor.userId(), now);
            if (publish) {
                question.publish(validators, now);
            }
            created.add(question);
        }
        questions.saveAll(created);
        audit.byUser(actor, AssessmentAudit.QUESTIONS_IMPORTED, AssessmentAudit.BANK, bankId, origin,
                Map.of("count", created.size(), "published", publish));
        return new ImportResult(created.size(), publish, created.stream().map(Question::id).toList());
    }
}
