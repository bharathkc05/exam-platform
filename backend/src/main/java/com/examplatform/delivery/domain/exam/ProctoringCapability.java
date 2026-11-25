package com.examplatform.delivery.domain.exam;

import java.util.EnumSet;
import java.util.Set;

/**
 * Individually toggled proctoring features (PRD EXM-2, ARCHITECTURE §3.5) with their dependencies and the phase
 * that delivers them.
 */
public enum ProctoringCapability {

    LOCKDOWN(PlatformPhase.P1),
    SCREEN_SHARE_REQUIRED(PlatformPhase.P1),
    WEBCAM_REQUIRED(PlatformPhase.P1),
    AI_FACE_MONITORING(PlatformPhase.P2),
    EVIDENCE_SNAPSHOTS(PlatformPhase.P2),
    LIVE_PROCTORING(PlatformPhase.P4);

    private final PlatformPhase phase;

    ProctoringCapability(PlatformPhase phase) {
        this.phase = phase;
    }

    public PlatformPhase phase() {
        return phase;
    }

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
