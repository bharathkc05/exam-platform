package com.examplatform.delivery.domain.exam;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Editable configuration of an exam (PRD EXM-1, EXM-2, SPT-1, RES-1/2, GRD-3, PRV-2, LIV-4). */
public record ExamSettings(
        String title,
        String instructions,
        UUID paperId,
        ExamWindow window,
        CapabilitySet capabilities,
        boolean spotlightEnabled,
        int spotlightRadiusPx,
        ResultReleaseMode releaseMode,
        ResultVisibility visibility,
        boolean floorTotalAtZero,
        int snapshotLeadMinutes,
        int maxPauseMinutes,
        int evidenceRetentionDays) {

    public static final int DEFAULT_SPOTLIGHT_RADIUS = 120;
    public static final int DEFAULT_SNAPSHOT_LEAD = 30;
    public static final int DEFAULT_MAX_PAUSE = 15;
    public static final int DEFAULT_RETENTION_DAYS = 90;

    public ExamSettings {
        Objects.requireNonNull(capabilities, "capabilities");
        title = title == null ? null : title.strip();
        instructions = instructions == null || instructions.isBlank() ? null : instructions.strip();
    }

    /** @return human-readable violations, empty when the configuration is valid */
    public List<String> violations(Set<ProctoringCapability> enabledCapabilities) {
        List<String> problems = new ArrayList<>();
        if (title == null || title.isEmpty() || title.length() > 200) {
            problems.add("title must be 1-200 characters");
        }
        if (instructions != null && instructions.length() > 20_000) {
            problems.add("instructions are at most 20000 characters");
        }
        if (paperId == null) {
            problems.add("paperId is required");
        }
        if (window == null) {
            problems.add("the exam window is required");
        } else {
            problems.addAll(window.violations());
        }
        if (releaseMode == null || visibility == null) {
            problems.add("resultReleaseMode and resultVisibility are required");
        }
        if (spotlightRadiusPx < 80 || spotlightRadiusPx > 200) {
            problems.add("spotlightRadiusPx must be within 80..200");
        }
        if (snapshotLeadMinutes < 10 || snapshotLeadMinutes > 120) {
            problems.add("snapshotLeadMinutes must be within 10..120");
        }
        if (maxPauseMinutes < 1 || maxPauseMinutes > 60) {
            problems.add("maxPauseMinutes must be within 1..60");
        }
        if (evidenceRetentionDays < 30 || evidenceRetentionDays > 180) {
            problems.add("evidenceRetentionDays must be within 30..180");
        }
        problems.addAll(capabilities.violations(enabledCapabilities));
        return problems;
    }
}
