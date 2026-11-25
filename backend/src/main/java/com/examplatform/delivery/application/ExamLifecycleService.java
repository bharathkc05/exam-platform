package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.domain.exam.ExamStatus;
import com.examplatform.delivery.persistence.AttemptSnapshotDao;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.delivery.persistence.ExamRosterDao;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The exam clock (PRD §7.2, RES-5; ARCHITECTURE §7.1): opens SCHEDULED exams at T0 and closes OPEN exams once the
 * window plus the largest accommodation has passed and every attempt is graded or never started. Each exam is its
 * own transaction; a lost optimistic-lock race is retried on the next tick.
 */
@Service
public class ExamLifecycleService {

    private static final Logger log = LoggerFactory.getLogger(ExamLifecycleService.class);

    private final ExamRepository exams;
    private final ExamRosterDao roster;
    private final AttemptSnapshotDao attempts;
    private final DeliveryEvents events;
    private final TransactionTemplate tx;

    ExamLifecycleService(ExamRepository exams, ExamRosterDao roster, AttemptSnapshotDao attempts,
                         DeliveryEvents events, TransactionTemplate tx) {
        this.exams = exams;
        this.roster = roster;
        this.attempts = attempts;
        this.events = events;
        this.tx = tx;
    }

    public void tick(Instant now) {
        for (UUID examId : exams.findIdsDueToOpen(ExamStatus.SCHEDULED, now)) {
            inTransaction(examId, exam -> {
                if (exam.status() == ExamStatus.SCHEDULED) {
                    exam.open(now);
                    events.publishPending(exam);
                }
            });
        }
        for (UUID examId : exams.findIdsPastHardClose(ExamStatus.OPEN, now)) {
            inTransaction(examId, exam -> {
                Instant effectiveClose = exam.window().hardCloseAt().plusSeconds(roster.maxExtraSeconds(examId));
                if (exam.status() == ExamStatus.OPEN && !now.isBefore(effectiveClose)
                        && !attempts.hasUnfinishedAttempts(examId)) {
                    exam.close(now);
                    events.publishPending(exam);
                }
            });
        }
    }

    private void inTransaction(UUID examId, Consumer<Exam> action) {
        try {
            tx.executeWithoutResult(s -> exams.findById(examId).ifPresent(action));
        } catch (OptimisticLockingFailureException e) {
            log.debug("Exam {} changed concurrently; retrying on the next tick", examId);
        }
    }
}
