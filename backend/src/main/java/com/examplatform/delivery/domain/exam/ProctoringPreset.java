package com.examplatform.delivery.domain.exam;

import java.util.EnumSet;

/** PRD EXM-2: UI presets are named capability sets, not modes. */
public enum ProctoringPreset {

    NONE,
    AI_ONLY,
    HUMAN_LIVE,
    HYBRID;

    public CapabilitySet capabilities() {
        EnumSet<ProctoringCapability> ai = EnumSet.of(ProctoringCapability.LOCKDOWN,
                ProctoringCapability.SCREEN_SHARE_REQUIRED, ProctoringCapability.WEBCAM_REQUIRED,
                ProctoringCapability.AI_FACE_MONITORING, ProctoringCapability.EVIDENCE_SNAPSHOTS);
        EnumSet<ProctoringCapability> live = EnumSet.of(ProctoringCapability.LOCKDOWN,
                ProctoringCapability.SCREEN_SHARE_REQUIRED, ProctoringCapability.WEBCAM_REQUIRED,
                ProctoringCapability.LIVE_PROCTORING);
        return switch (this) {
            case NONE -> CapabilitySet.of(EnumSet.noneOf(ProctoringCapability.class));
            case AI_ONLY -> CapabilitySet.of(ai);
            case HUMAN_LIVE -> CapabilitySet.of(live);
            case HYBRID -> {
                EnumSet<ProctoringCapability> union = EnumSet.copyOf(ai);
                union.addAll(live);
                yield CapabilitySet.of(union);
            }
        };
    }
}
