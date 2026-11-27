package com.examplatform.audit.web;

import com.examplatform.audit.application.AuditQueryService;
import com.examplatform.audit.application.ChainVerifier;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Audit search and chain verification (PRD AUD-1/AUD-2; ARCHITECTURE §6.2 audit). ADMIN only. */
@RestController
@PreAuthorize("hasRole('ADMIN')")
class AuditController {

    private final AuditQueryService query;
    private final ChainVerifier verifier;

    AuditController(AuditQueryService query, ChainVerifier verifier) {
        this.query = query;
        this.verifier = verifier;
    }

    @GetMapping("/api/admin/audit")
    AuditQueryService.Page search(@RequestParam(required = false) UUID examId,
                                  @RequestParam(required = false) UUID actorId,
                                  @RequestParam(required = false) UUID targetId,
                                  @RequestParam(required = false) String action,
                                  @RequestParam(required = false) Instant from,
                                  @RequestParam(required = false) Instant to,
                                  @RequestParam(required = false) Long beforeSeq,
                                  @RequestParam(required = false) Integer limit) {
        return query.search(examId, actorId, targetId, action, from, to, beforeSeq, limit);
    }

    @PostMapping("/api/admin/audit/verify")
    ChainVerifier.Report verify() {
        return verifier.verify();
    }
}
