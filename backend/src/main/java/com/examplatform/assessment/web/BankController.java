package com.examplatform.assessment.web;

import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.application.BankService;
import com.examplatform.assessment.application.BankTransferService;
import com.examplatform.assessment.application.QuestionInput;
import com.examplatform.assessment.application.QuestionService;
import com.examplatform.assessment.application.QuestionView;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.PageDto;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Question banks, their questions and JSON import/export (PRD QB-1, QB-5; ARCHITECTURE §6.2 assessment). */
@RestController
@RequestMapping("/api/banks")
@PreAuthorize("hasRole('EXAMINER')")
class BankController {

    record CreateBankRequest(@NotBlank @Size(max = 200) String name, @Size(max = 2_000) String description) {
    }

    private final BankService banks;
    private final QuestionService questions;
    private final BankTransferService transfer;

    BankController(BankService banks, QuestionService questions, BankTransferService transfer) {
        this.banks = banks;
        this.questions = questions;
        this.transfer = transfer;
    }

    @GetMapping
    List<BankService.BankView> list() {
        return banks.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    BankService.BankView create(@AuthenticationPrincipal CurrentUser actor, @Valid @RequestBody CreateBankRequest request,
                                HttpServletRequest http) {
        return banks.create(actor, request.name(), request.description(), RequestOrigin.of(http));
    }

    @GetMapping("/{bankId}")
    BankService.BankView get(@PathVariable UUID bankId) {
        return banks.get(bankId);
    }

    @GetMapping("/{bankId}/questions")
    PageDto<QuestionService.QuestionSummary> questions(@PathVariable UUID bankId,
                                                        @RequestParam(required = false) QuestionStatus status,
                                                        @RequestParam(required = false) QuestionType type,
                                                        @RequestParam(required = false) String tag,
                                                        @RequestParam(required = false) Boolean currentOnly,
                                                        @RequestParam(required = false) String q,
                                                        @RequestParam(required = false) String cursor,
                                                        @RequestParam(required = false) Integer limit) {
        return questions.list(bankId, status, type, tag, currentOnly, q, cursor, limit);
    }

    /** Creates DRAFT version 1 (PRD QB-4). */
    @PostMapping("/{bankId}/questions")
    @ResponseStatus(HttpStatus.CREATED)
    QuestionView createQuestion(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID bankId,
                                @RequestBody @NotNull QuestionInput input) {
        return questions.createDraft(actor, bankId, input);
    }

    /** PRD QB-8: hide from the library and the paper editor (owner only). */
    @PostMapping("/{bankId}/archive")
    BankService.BankView archive(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID bankId, HttpServletRequest http) {
        return banks.archive(actor, bankId, RequestOrigin.of(http));
    }

    @PostMapping("/{bankId}/restore")
    BankService.BankView restore(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID bankId, HttpServletRequest http) {
        return banks.restore(actor, bankId, RequestOrigin.of(http));
    }

    /** PRD QB-8: permanent, only while no paper uses the bank's questions (409 BANK_IN_USE otherwise). */
    @DeleteMapping("/{bankId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID bankId, HttpServletRequest http) {
        banks.delete(actor, bankId, RequestOrigin.of(http));
    }

    @GetMapping("/{bankId}/export")
    BankTransferService.BankDocument export(@PathVariable UUID bankId) {
        return transfer.export(bankId);
    }

    @PostMapping("/{bankId}/import")
    @ResponseStatus(HttpStatus.CREATED)
    BankTransferService.ImportResult importQuestions(@AuthenticationPrincipal CurrentUser actor, @PathVariable UUID bankId,
                                                     @RequestBody @NotNull BankTransferService.BankDocument document,
                                                     @RequestParam(defaultValue = "false") boolean publish,
                                                     HttpServletRequest http) {
        return transfer.importInto(actor, bankId, document, publish, RequestOrigin.of(http));
    }
}
