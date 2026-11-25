package com.examplatform.delivery.persistence;

import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.domain.exam.ExamStatus;
import com.examplatform.delivery.domain.exam.ResultReleaseMode;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ExamRepository extends JpaRepository<Exam, UUID> {

    /** Exams due to open (PRD §7.2). */
    @Query("select e.id from Exam e where e.status = :status and e.window.entryOpensAt <= :now")
    List<UUID> findIdsDueToOpen(ExamStatus status, Instant now);

    /** OPEN exams whose window has ended; closing additionally requires terminal attempts (PRD RES-5). */
    @Query("select e.id from Exam e where e.status = :status and e.window.hardCloseAt <= :now")
    List<UUID> findIdsPastHardClose(ExamStatus status, Instant now);

    /** CLOSED exams that release automatically (PRD RES-1). */
    @Query("select e.id from Exam e where e.status = :status and e.releaseMode in :modes")
    List<UUID> findIdsByStatusAndReleaseModes(ExamStatus status, Collection<ResultReleaseMode> modes);

    /** Released exams due for automatic archiving (PRD §7.2: 365 days after release). */
    @Query("select e.id from Exam e where e.status = :status and e.releasedAt <= :before")
    List<UUID> findIdsReleasedBefore(ExamStatus status, Instant before);

    /** Exams whose snapshot generation window has begun and that still accept candidates (PRD SNP-1, EXM-6). */
    @Query("select e from Exam e where e.status in :statuses and e.window.entryClosesAt > :now")
    List<Exam> findAcceptingCandidates(Collection<ExamStatus> statuses, Instant now);
}
