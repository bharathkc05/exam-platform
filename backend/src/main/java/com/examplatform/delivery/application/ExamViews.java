package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.domain.exam.ExamStatus;
import com.examplatform.delivery.domain.exam.ProctoringCapability;
import com.examplatform.delivery.domain.exam.ResultReleaseMode;
import com.examplatform.delivery.domain.exam.ResultVisibility;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Read models returned by the exam endpoints. */
public final class ExamViews {

    private ExamViews() {
    }

    /** Examiner view of an exam. The access code is never returned, only whether one is set. */
    public record ExamView(UUID id, String title, String instructions, UUID paperId, ExamStatus status,
                           Instant entryOpensAt, Instant entryClosesAt, Instant hardCloseAt, int durationMinutes,
                           boolean accessCodeSet, Set<ProctoringCapability> capabilities, boolean spotlightEnabled,
                           int spotlightRadiusPx, ResultReleaseMode resultReleaseMode, ResultVisibility resultVisibility,
                           boolean floorTotalAtZero, int snapshotLeadMinutes, int maxPauseMinutes,
                           int evidenceRetentionDays, List<UUID> cohortIds, List<UUID> candidateIds, List<UUID> owners,
                           Exam.SnapshotJobStatus snapshotJobStatus, Instant publishedAt, Instant createdAt) {
        public ExamView {
            capabilities = Set.copyOf(capabilities);
            cohortIds = List.copyOf(cohortIds);
            candidateIds = List.copyOf(candidateIds);
            owners = List.copyOf(owners);
        }
    }

    /** A materialized candidate with accommodation (PRD ACC-1) and attempt state. */
    public record CandidateView(UUID userId, String fullName, String externalId, String source, int extraMinutes,
                                int extraSeconds, boolean accessibilityMode, String notes, UUID attemptId,
                                String attemptStatus) {
    }

    /** PRD SNP-3: progress of snapshot generation with failures and reasons. */
    public record SnapshotJobView(Exam.SnapshotJobStatus status, Instant startsAt, int total, int generated,
                                  int failed, List<SnapshotFailure> failures) {
        public SnapshotJobView {
            failures = List.copyOf(failures);
        }
    }

    public record SnapshotFailure(UUID attemptId, UUID candidateId, String reason, int failures, Instant lastFailedAt) {
    }

    /** @param proctorName display name in responses (added for the examiner UI); ignored in requests */
    public record ProctorAssignmentView(UUID proctorId, List<UUID> candidateIds, String proctorName) {
        public ProctorAssignmentView {
            candidateIds = candidateIds == null ? List.of() : List.copyOf(candidateIds);
        }
    }
}
