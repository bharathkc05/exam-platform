package com.examplatform.delivery.domain.exam;

import static com.examplatform.delivery.domain.exam.ProctoringCapability.AI_FACE_MONITORING;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.EVIDENCE_SNAPSHOTS;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.LIVE_PROCTORING;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.LOCKDOWN;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.SCREEN_SHARE_REQUIRED;
import static com.examplatform.delivery.domain.exam.ProctoringCapability.WEBCAM_REQUIRED;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CapabilitySetTest {

    private static final Set<ProctoringCapability> ALL = EnumSet.allOf(ProctoringCapability.class);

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
        assertThat(CapabilitySet.of(List.of(AI_FACE_MONITORING)).violations(ALL))
                .containsExactly("AI_FACE_MONITORING requires WEBCAM_REQUIRED");
        assertThat(CapabilitySet.of(List.of(LIVE_PROCTORING, WEBCAM_REQUIRED)).violations(ALL))
                .containsExactly("LIVE_PROCTORING requires SCREEN_SHARE_REQUIRED");
        assertThat(CapabilitySet.of(List.of(EVIDENCE_SNAPSHOTS)).violations(ALL))
                .singleElement().satisfies(v -> assertThat(v).startsWith("EVIDENCE_SNAPSHOTS requires one of"));
        assertThat(CapabilitySet.of(List.of(EVIDENCE_SNAPSHOTS, SCREEN_SHARE_REQUIRED)).violations(ALL))
                .isEmpty();
        assertThat(ProctoringPreset.HYBRID.capabilities().violations(ALL)).isEmpty();
    }

    @Test
    @DisplayName("EXM-2, AD-20: capabilities the deployment does not offer are rejected; live proctoring is offered by default")
    void enabledCapabilities() {
        Set<ProctoringCapability> offered = EnumSet.of(LOCKDOWN, SCREEN_SHARE_REQUIRED, WEBCAM_REQUIRED, LIVE_PROCTORING);
        assertThat(ProctoringPreset.AI_ONLY.capabilities().violations(offered))
                .contains("AI_FACE_MONITORING is not enabled on this platform", "EVIDENCE_SNAPSHOTS is not enabled on this platform");
        assertThat(ProctoringPreset.HUMAN_LIVE.capabilities().violations(offered)).isEmpty();
    }

    @Test
    @DisplayName("PRD §5.6 step 7: camera, screen, AI or live capabilities require DPDP consent; lockdown alone does not")
    void consent() {
        assertThat(CapabilitySet.of(List.of(LOCKDOWN)).requiresConsent()).isFalse();
        assertThat(CapabilitySet.of(List.of(LOCKDOWN, SCREEN_SHARE_REQUIRED)).requiresConsent()).isTrue();
        assertThat(CapabilitySet.fromNames(new String[] {"WEBCAM_REQUIRED"}).requiresConsent()).isTrue();
    }
}
