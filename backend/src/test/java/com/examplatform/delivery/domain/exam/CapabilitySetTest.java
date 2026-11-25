package com.examplatform.delivery.domain.exam;

import static com.examplatform.delivery.domain.exam.ProctoringCapability.AI_FACE_MONITORING;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.EVIDENCE_SNAPSHOTS;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.LIVE_PROCTORING;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.LOCKDOWN;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.SCREEN_SHARE_REQUIRED;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.WEBCAM_REQUIRED;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CapabilitySetTest {

    @Test
    @DisplayName("EXM-2: presets are the documented capability sets")
    void presets() {
        assertThat(ProctoringPreset.NONE.capabilities().values()).isEmpty();
        assertThat(ProctoringPreset.AI_ONLY.capabilities().values()).containsExactlyInAnyOrder(
                LOCKDOWN, SCREEN_SHARE_REQUIRED, WEBCAM_REQUIRED, AI_FACE_MONITORING, EVIDENCE_SNAPSHOTS);
        assertThat(ProctoringPreset.HUMAN_LIVE.capabilities().values()).containsExactlyInAnyOrder(
                LOCKDOWN, SCREEN_SHARE_REQUIRED, WEBCAM_REQUIRED, LIVE_PROCTORING);
        assertThat(ProctoringPreset.HYBRID.capabilities().values()).containsExactlyInAnyOrder(
                LOCKDOWN, SCREEN_SHARE_REQUIRED, WEBCAM_REQUIRED, AI_FACE_MONITORING, EVIDENCE_SNAPSHOTS, LIVE_PROCTORING);
    }

    @Test
    @DisplayName("EXM-2: dependency violations are reported (AI needs webcam, live needs both, evidence needs one)")
    void dependencies() {
        assertThat(CapabilitySet.of(List.of(AI_FACE_MONITORING)).violations(PlatformPhase.P4))
                .containsExactly("AI_FACE_MONITORING requires WEBCAM_REQUIRED");
        assertThat(CapabilitySet.of(List.of(LIVE_PROCTORING, WEBCAM_REQUIRED)).violations(PlatformPhase.P4))
                .containsExactly("LIVE_PROCTORING requires SCREEN_SHARE_REQUIRED");
        assertThat(CapabilitySet.of(List.of(EVIDENCE_SNAPSHOTS)).violations(PlatformPhase.P4))
                .singleElement().satisfies(v -> assertThat(v).startsWith("EVIDENCE_SNAPSHOTS requires one of"));
        assertThat(CapabilitySet.of(List.of(EVIDENCE_SNAPSHOTS, SCREEN_SHARE_REQUIRED)).violations(PlatformPhase.P4))
                .isEmpty();
        assertThat(ProctoringPreset.HYBRID.capabilities().violations(PlatformPhase.P4)).isEmpty();
    }

    @Test
    @DisplayName("PRD §4: capabilities of later phases are rejected in P1")
    void phaseGating() {
        assertThat(ProctoringPreset.AI_ONLY.capabilities().violations(PlatformPhase.P1))
                .contains("AI_FACE_MONITORING is available from phase P2", "EVIDENCE_SNAPSHOTS is available from phase P2");
        assertThat(CapabilitySet.of(List.of(LOCKDOWN, SCREEN_SHARE_REQUIRED, WEBCAM_REQUIRED))
                .violations(PlatformPhase.P1)).isEmpty();
    }

    @Test
    @DisplayName("PRD §5.6 step 7: camera, screen, AI or live capabilities require DPDP consent; lockdown alone does not")
    void consent() {
        assertThat(CapabilitySet.of(List.of(LOCKDOWN)).requiresConsent()).isFalse();
        assertThat(CapabilitySet.of(List.of(LOCKDOWN, SCREEN_SHARE_REQUIRED)).requiresConsent()).isTrue();
        assertThat(CapabilitySet.fromNames(new String[] {"WEBCAM_REQUIRED"}).requiresConsent()).isTrue();
    }
}
