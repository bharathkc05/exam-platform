package com.examplatform.proctoring.web;

import com.examplatform.proctoring.application.LiveService;
import com.examplatform.proctoring.application.LiveViews;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.RequestOrigin;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Live proctoring endpoints (ARCHITECTURE §6.2; PRD LIV-1, LIV-2). Ownership and assignment are checked in the service. */
@RestController
class LiveController {

    private final LiveService live;

    LiveController(LiveService live) {
        this.live = live;
    }

    /** PRD LIV-1: the candidate's publish-only join token. */
    @PostMapping("/api/attempts/{attemptId}/livekit-token")
    @PreAuthorize("hasRole('STUDENT')")
    LiveViews.JoinToken candidateToken(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID attemptId) {
        return live.candidateToken(user, attemptId);
    }

    @GetMapping("/api/proctor/exams")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    List<LiveViews.LiveExam> exams(@AuthenticationPrincipal CurrentUser user) {
        return live.exams(user);
    }

    @GetMapping("/api/proctor/exams/{examId}/live")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    LiveViews.Grid grid(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID examId) {
        return live.grid(user, examId);
    }

    /** PRD LIV-2: hidden, subscribe-only join token (audited). */
    @PostMapping("/api/proctor/exams/{examId}/livekit-token")
    @PreAuthorize("hasAnyRole('PROCTOR', 'ADMIN')")
    LiveViews.JoinToken staffToken(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID examId,
                                   HttpServletRequest http) {
        return live.staffToken(user, examId, RequestOrigin.of(http));
    }
}
