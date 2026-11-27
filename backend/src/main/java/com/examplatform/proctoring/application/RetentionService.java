package com.examplatform.proctoring.application;

import com.examplatform.delivery.api.ExamQueryFacade;
import com.examplatform.proctoring.persistence.RetentionDao;
import com.examplatform.shared.auditing.AuditTrail;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.events.exam.ExamLifecycleEvent;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import com.examplatform.shared.storage.ObjectStorage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Evidence retention (PRD PRV-2, F27; AD-13 layer a). When results are released the exam's purge date is set to
 * release + evidenceRetentionDays; a daily job then deletes each attempt's {@code evidence/{examId}/{attemptId}/}
 * prefix (proctor captures and the baseline photo) unless the attempt's review case is still open, in which case it
 * waits for the resolution. Each run is audited with counts only. The 200-day bucket lifecycle rule is the backstop.
 */
@Service
public class RetentionService {

    static final String GROUP = "proctoring-retention";
    static final String EVIDENCE_PURGED = "EVIDENCE_PURGED";
    static final int DEFAULT_RETENTION_DAYS = 90;
    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);

    private final RetentionDao retention;
    private final ExamQueryFacade exams;
    private final ObjectStorage storage;
    private final ProcessedEventGuard guard;
    private final AuditTrail audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    RetentionService(RetentionDao retention, ExamQueryFacade exams, ObjectStorage storage, ProcessedEventGuard guard,
                     AuditTrail audit, TransactionTemplate tx, Clock clock) {
        this.retention = retention;
        this.exams = exams;
        this.storage = storage;
        this.guard = guard;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
    }

    /** {@code proctoring-retention}: on RESULTS_RELEASED, schedule the exam's purge. */
    @Transactional
    public void onExamLifecycle(EventEnvelope<ExamLifecycleEvent> envelope) {
        ExamLifecycleEvent event = envelope.payload();
        if (!guard.firstTime(GROUP, envelope.eventId()) || event.kind() != ExamLifecycleEvent.Kind.RESULTS_RELEASED) {
            return;
        }
        int days = exams.evidenceRetentionDays(event.examId()).orElse(DEFAULT_RETENTION_DAYS);
        Instant due = event.at().plus(Duration.ofDays(days));
        retention.schedule(event.examId(), event.at(), days, due);
        retention.setEvidencePurgeAfter(event.examId(), due);
    }

    /**
     * The daily purge (leader-elected). Each exam commits on its own, so one failing storage call does not block the
     * others; purging an attempt twice is harmless.
     *
     * @return number of attempts purged
     */
    public int purgeDue() {
        Instant now = clock.instant();
        int purged = 0;
        for (RetentionDao.DueExam due : retention.due(now)) {
            try {
                Integer count = tx.execute(s -> purgeExam(due.examId(), now));
                purged += count == null ? 0 : count;
            } catch (RuntimeException e) {
                log.warn("Evidence purge failed for exam {}; retrying on the next run ({})", due.examId(),
                        e.getClass().getSimpleName());
            }
        }
        return purged;
    }

    private int purgeExam(UUID examId, Instant now) {
        List<UUID> attemptIds = exams.roster(examId).stream().map(ExamQueryFacade.RosterEntry::attemptId)
                .filter(Objects::nonNull).toList();
        Set<UUID> done = retention.purgedAttempts(examId);
        List<UUID> pending = attemptIds.stream().filter(id -> !done.contains(id)).toList();
        Set<UUID> open = retention.withOpenCase(pending);
        int purged = 0;
        int objects = 0;
        for (UUID attemptId : pending) {
            if (!open.contains(attemptId)) {
                objects += purgeAttempt(examId, attemptId, "RETENTION", now);
                purged++;
            }
        }
        if (open.isEmpty()) {
            retention.complete(examId, now);
        }
        if (purged > 0 || open.isEmpty()) {
            audit.record(new AuditEvent(null, "SYSTEM", EVIDENCE_PURGED, "Exam", examId, examId, null, null, "RETENTION",
                    Map.of("attempts", purged, "objects", objects, "deferredOpenCases", open.size())));
        }
        return purged;
    }

    /** Deletes the attempt's evidence prefix in storage and marks its evidence rows purged (PRV-2, PRV-3). */
    @Transactional(propagation = Propagation.MANDATORY)
    public int purgeAttempt(UUID examId, UUID attemptId, String reason, Instant now) {
        int deleted = storage.deletePrefix(storage.properties().evidenceBucket(), prefix(examId, attemptId));
        retention.markEvidencePurged(attemptId, now);
        retention.recordPurge(attemptId, examId, reason, deleted, now);
        return deleted;
    }

    static String prefix(UUID examId, UUID attemptId) {
        return "evidence/" + examId + "/" + attemptId + "/";
    }
}
