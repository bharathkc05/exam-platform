package com.examplatform.delivery.web;

import com.examplatform.delivery.application.AttemptViews;
import com.examplatform.delivery.application.SystemCheckService;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** System check, consent and baseline upload (PRD §5.6, SYS-1, PRV-1; ARCHITECTURE §4.1, §6.2). */
@RestController
@RequestMapping("/api/attempts/{attemptId}")
@PreAuthorize("hasRole('STUDENT')")
class SystemCheckController {

    record ConsentRequest(@NotBlank @Size(max = 64) String version,
                          @NotNull @Pattern(regexp = "ACCEPTED|DECLINED") String decision) {
    }

    record DeclarationRequest(@NotBlank @Size(max = 64) String version) {
    }

    private final SystemCheckService systemCheck;

    SystemCheckController(SystemCheckService systemCheck) {
        this.systemCheck = systemCheck;
    }

    @GetMapping("/system-check/config")
    AttemptViews.SystemCheckConfig config(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId) {
        return systemCheck.config(user, attemptId);
    }

    @PostMapping("/consent")
    AttemptViews.ConsentRecorded consent(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                                         @RequestBody @Valid ConsentRequest request, HttpServletRequest http) {
        return systemCheck.consent(user, attemptId, request.version(), "ACCEPTED".equals(request.decision()),
                RequestOrigin.of(http));
    }

    /** PRD SYS-4: the honesty declaration on the details step. */
    @PostMapping("/declaration")
    AttemptViews.DeclarationRecorded declare(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                                             @RequestBody @Valid DeclarationRequest request, HttpServletRequest http) {
        return systemCheck.declare(user, attemptId, request.version(), RequestOrigin.of(http));
    }

    @PostMapping("/baseline/presign")
    AttemptViews.BaselineUpload presignBaseline(@AuthenticationPrincipal CurrentUser user,
                                                @PathVariable UUID attemptId, HttpServletRequest http) {
        return systemCheck.presignBaseline(user, attemptId, RequestOrigin.of(http));
    }

    @PostMapping("/system-check")
    AttemptViews.SystemCheckResult submit(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId,
                                          @RequestBody @NotNull SystemCheckService.Submission submission,
                                          HttpServletRequest http) {
        return systemCheck.submit(user, attemptId, submission, RequestOrigin.of(http));
    }
}
