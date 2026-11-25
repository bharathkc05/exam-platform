package com.examplatform.delivery.application;

import com.examplatform.delivery.domain.exam.ProctoringCapability;
import com.examplatform.delivery.domain.exam.ProctoringPreset;
import com.examplatform.delivery.domain.exam.ResultReleaseMode;
import com.examplatform.delivery.domain.exam.ResultVisibility;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Exam configuration as submitted by an examiner (PRD EXM-1, EXM-2, EXM-7).
 *
 * @param capabilities explicit capabilities; when absent, {@code preset} applies (default NONE)
 * @param accessCode   {@code null} keeps the current code, {@code ""} removes it, anything else sets it
 */
public record ExamInput(
        String title,
        String instructions,
        UUID paperId,
        List<UUID> cohortIds,
        List<UUID> candidateIds,
        Instant entryOpensAt,
        Instant entryClosesAt,
        Instant hardCloseAt,
        Integer durationMinutes,
        String accessCode,
        ProctoringPreset preset,
        List<ProctoringCapability> capabilities,
        Boolean spotlightEnabled,
        Integer spotlightRadiusPx,
        ResultReleaseMode resultReleaseMode,
        ResultVisibility resultVisibility,
        Boolean floorTotalAtZero,
        Integer snapshotLeadMinutes,
        Integer maxPauseMinutes,
        Integer evidenceRetentionDays) {

    public ExamInput {
        cohortIds = cohortIds == null ? List.of() : List.copyOf(cohortIds);
        candidateIds = candidateIds == null ? List.of() : List.copyOf(candidateIds);
    }

    @Override
    public String toString() {
        return "ExamInput[title=" + title + ", paperId=" + paperId + ", accessCode=redacted]";
    }
}
