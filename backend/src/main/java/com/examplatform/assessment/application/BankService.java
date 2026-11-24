package com.examplatform.assessment.application;

import com.examplatform.assessment.domain.question.AssessmentRuleViolation;
import com.examplatform.assessment.domain.question.QuestionBank;
import com.examplatform.assessment.persistence.QuestionBankRepository;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Question banks (PRD QB-1). Every EXAMINER may read every bank and draw pools from it (a shared library); only
 * the bank's owner may add or change its questions.
 */
@Service
public class BankService {

    public record BankView(UUID id, String name, String description, UUID ownerId, Instant createdAt) {
    }

    private final QuestionBankRepository banks;
    private final AssessmentAudit audit;
    private final UuidV7 ids;
    private final Clock clock;

    BankService(QuestionBankRepository banks, AssessmentAudit audit, UuidV7 ids, Clock clock) {
        this.banks = banks;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public BankView create(CurrentUser actor, String name, String description, RequestOrigin origin) {
        QuestionBank bank;
        try {
            bank = new QuestionBank(ids.next(), name, description, actor.userId(), clock.instant());
        } catch (AssessmentRuleViolation e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, e.getMessage());
        }
        banks.save(bank);
        audit.byUser(actor, AssessmentAudit.BANK_CREATED, AssessmentAudit.BANK, bank.id(), origin, Map.of());
        return view(bank);
    }

    @Transactional(readOnly = true)
    public List<BankView> list() {
        return banks.findAllByOrderByNameAsc().stream().map(BankService::view).toList();
    }

    @Transactional(readOnly = true)
    public BankView get(UUID bankId) {
        return view(find(bankId));
    }

    QuestionBank find(UUID bankId) {
        return banks.findById(bankId).orElseThrow(() -> ApiException.notFound("Question bank not found"));
    }

    /** The bank, if the actor owns it; 403 otherwise. */
    QuestionBank requireOwned(UUID bankId, CurrentUser actor) {
        QuestionBank bank = find(bankId);
        if (!bank.isOwnedBy(actor.userId())) {
            throw ApiException.forbidden("Only the bank's owner can change its questions");
        }
        return bank;
    }

    static BankView view(QuestionBank bank) {
        return new BankView(bank.id(), bank.name(), bank.description(), bank.ownerId(), bank.createdAt());
    }
}
