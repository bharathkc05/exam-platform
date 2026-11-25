package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.exam.ProctoringCapability;
import com.examplatform.delivery.persistence.CandidateExamQueries;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The candidate dashboard (PRD §6.1 step 1): upcoming, active and past exams with what each requires, so the
 * candidate knows before T0 that, say, webcam and screen share on Chrome/Edge are needed. Cancelled exams stay
 * listed as CANCELLED, which is how candidates learn of a cancellation (PRD EXM-5).
 */
@Service
public class CandidateExamService {

    /**
     * @param effectiveDurationMinutes the duration including the candidate's extra time (PRD ACC-2)
     * @param spotlight                whether the spotlight applies to this candidate (PRD SPT-1/SPT-2)
     */
    public record MyExam(UUID attemptId, UUID examId, String title, String instructions, String examStatus,
                         String attemptStatus, Instant entryOpensAt, Instant entryClosesAt, Instant hardCloseAt,
                         int durationMinutes, int effectiveDurationMinutes, boolean accessCodeRequired,
                         List<ProctoringCapability> requirements, boolean spotlight, boolean accessibilityMode) {
        public MyExam {
            requirements = List.copyOf(requirements);
        }
    }

    private final CandidateExamQueries queries;

    CandidateExamService(CandidateExamQueries queries) {
        this.queries = queries;
    }

    @Transactional(readOnly = true)
    public List<MyExam> myExams(UUID userId) {
        return queries.forCandidate(userId).stream()
                .map(r -> new MyExam(r.attemptId(), r.examId(), r.title(), r.instructions(), r.examStatus(),
                        r.attemptStatus(), r.entryOpensAt(), r.entryClosesAt(), r.hardCloseAt(),
                        r.durationSeconds() / 60, (r.durationSeconds() + r.extraSeconds()) / 60,
                        r.accessCodeRequired(),
                        r.capabilities().stream().map(ProctoringCapability::valueOf).toList(),
                        r.spotlightEnabled() && !r.accessibilityMode(), r.accessibilityMode()))
                .toList();
    }
}
