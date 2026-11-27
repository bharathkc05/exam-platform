package com.examplatform.delivery.domain.exam;

import java.util.EnumSet;
import java.util.Set;

/**
 * Individually toggled proctoring features (PRD EXM-2, ARCHITECTURE §3.5) with their dependencies. Which of them a
 * deployment offers is configured, not derived from the phase (AD-20).
 */
public enum ProctoringCapability {

    LOCKDOWN,
    SCREEN_SHARE_REQUIRED,
    WEBCAM_REQUIRED,
    AI_FACE_MONITORING,
    EVIDENCE_SNAPSHOTS,
    LIVE_PROCTORING;

    /** Capabilities that must all be enabled together with this one. */
    public Set<ProctoringCapability> requires() {
        return switch (this) {
            case AI_FACE_MONITORING -> EnumSet.of(WEBCAM_REQUIRED);
            case LIVE_PROCTORING -> EnumSet.of(WEBCAM_REQUIRED, SCREEN_SHARE_REQUIRED);
            case LOCKDOWN, SCREEN_SHARE_REQUIRED, WEBCAM_REQUIRED, EVIDENCE_SNAPSHOTS -> EnumSet.noneOf(ProctoringCapability.class);
        };
    }

    /** At least one of these must be enabled together with this one (empty: no such rule). */
    public Set<ProctoringCapability> requiresAnyOf() {
        return this == EVIDENCE_SNAPSHOTS
                ? EnumSet.of(WEBCAM_REQUIRED, SCREEN_SHARE_REQUIRED)
                : EnumSet.noneOf(ProctoringCapability.class);
    }
}
