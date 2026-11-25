package com.examplatform.delivery.web;

import com.examplatform.delivery.application.CandidateExamService;
import com.examplatform.shared.security.CurrentUser;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/me/exams}: the candidate's exams with requirements (ARCHITECTURE §6.2 delivery). */
@RestController
class CandidateExamController {

    private final CandidateExamService exams;

    CandidateExamController(CandidateExamService exams) {
        this.exams = exams;
    }

    @GetMapping("/api/me/exams")
    @PreAuthorize("hasRole('STUDENT')")
    List<CandidateExamService.MyExam> myExams(@AuthenticationPrincipal CurrentUser user) {
        return exams.myExams(user.userId());
    }
}
