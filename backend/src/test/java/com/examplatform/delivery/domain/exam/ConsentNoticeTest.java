package com.examplatform.delivery.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ConsentNoticeTest {

    private static final CapabilitySet WEBCAM_SCREEN = CapabilitySet.of(Set.of(ProctoringCapability.WEBCAM_REQUIRED,
            ProctoringCapability.SCREEN_SHARE_REQUIRED, ProctoringCapability.LOCKDOWN));

    @Test
    @DisplayName("PRV-1 / §5.6 step 7: the notice lists data, purpose, audience, retention, rights and grievance contact")
    void contents() {
        ConsentNotice.Rendered notice = ConsentNotice.render(ConsentNotice.CURRENT_VERSION, "Midterm", WEBCAM_SCREEN,
                90, "dpo@example.org");
        assertThat(notice.text())
                .contains("Midterm", "webcam", "entire screen", "Why:", "Who sees it", "90 days", "Your rights",
                        "decline", "dpo@example.org")
                .doesNotContain("Live video");
        assertThat(notice.version()).isEqualTo(ConsentNotice.CURRENT_VERSION);
    }

    @Test
    @DisplayName("PRV-1: the hash identifies the exact text; any change of settings changes it")
    void hash() {
        ConsentNotice.Rendered a = ConsentNotice.render(ConsentNotice.CURRENT_VERSION, "Midterm", WEBCAM_SCREEN, 90, "c");
        ConsentNotice.Rendered b = ConsentNotice.render(ConsentNotice.CURRENT_VERSION, "Midterm", WEBCAM_SCREEN, 90, "c");
        ConsentNotice.Rendered c = ConsentNotice.render(ConsentNotice.CURRENT_VERSION, "Midterm", WEBCAM_SCREEN, 120, "c");
        assertThat(a.sha256()).isEqualTo(b.sha256()).hasSize(64).isNotEqualTo(c.sha256());
        assertThat(a.sha256()).isEqualTo(ConsentNotice.sha256(a.text()));
        assertThatThrownBy(() -> ConsentNotice.render("v0", "x", WEBCAM_SCREEN, 90, "c"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
