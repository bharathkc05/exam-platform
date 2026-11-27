package com.examplatform.delivery.application;

import com.examplatform.delivery.api.ExamQueryFacade;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.delivery.persistence.ExamRosterDao;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class ExamQueryFacadeService implements ExamQueryFacade {

    private final ExamRosterDao roster;
    private final ExamRepository exams;

    ExamQueryFacadeService(ExamRosterDao roster, ExamRepository exams) {
        this.roster = roster;
        this.exams = exams;
    }

    @Override
    public boolean isOwner(UUID examId, UUID userId) {
        return roster.isOwner(examId, userId);
    }

    @Override
    public boolean isAssignedProctor(UUID examId, UUID proctorId, UUID candidateId) {
        return candidateId == null ? roster.hasAnyAssignment(examId, proctorId)
                : roster.isAssignedProctor(examId, proctorId, candidateId);
    }

    @Override
    public List<UUID> examsAccessibleTo(UUID userId) {
        Set<UUID> ids = new LinkedHashSet<>(roster.examsOwnedBy(userId));
        ids.addAll(roster.examsAssignedTo(userId));
        return List.copyOf(ids);
    }

    @Override
    public Optional<String> title(UUID examId) {
        return exams.findById(examId).map(Exam::title);
    }

    @Override
    public List<LiveExam> liveExams(UUID userId, boolean admin) {
        return roster.liveExams(admin ? null : userId, null).stream().map(ExamQueryFacadeService::live).toList();
    }

    @Override
    public Optional<Integer> evidenceRetentionDays(UUID examId) {
        return exams.findById(examId).map(Exam::evidenceRetentionDays);
    }

    @Override
    public Optional<LiveExam> liveExam(UUID examId) {
        return roster.liveExams(null, examId).stream().findFirst().map(ExamQueryFacadeService::live);
    }

    @Override
    public List<RosterEntry> roster(UUID examId) {
        return roster.candidates(examId).stream()
                .map(c -> new RosterEntry(c.userId(), c.attemptId(), c.attemptStatus())).toList();
    }

    @Override
    public List<ProctorCoverage> proctorCoverage(UUID examId) {
        return roster.proctorAssignments(examId).stream()
                .map(a -> new ProctorCoverage(a.proctorId(), a.candidateId())).toList();
    }

    private static LiveExam live(ExamRosterDao.LiveExamRow row) {
        return new LiveExam(row.id(), row.title(), row.status(), row.entryOpensAt(), row.effectiveCloseAt());
    }
}
