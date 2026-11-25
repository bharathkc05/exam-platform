package com.examplatform.delivery.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.delivery.application.AttemptViews.CheckStep;
import com.examplatform.delivery.domain.exam.CapabilitySet;
import com.examplatform.delivery.domain.exam.ProctoringCapability;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SystemCheckRulesTest {

    @Test
    @DisplayName("NFR-9 / §5.6 step 1: desktop Chrome and Edge are recognized; mobile and other browsers are not")
    void browsers() {
        assertThat(SystemCheckService.browser("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"))
                .hasValueSatisfying(b -> assertThat(b.label()).isEqualTo("Chrome 142"));
        assertThat(SystemCheckService.browser("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36 Edg/142.0.0.0"))
                .hasValueSatisfying(b -> assertThat(b.name()).isEqualTo("Edge"));
        assertThat(SystemCheckService.browser("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/142.0 "
                + "Mobile Safari/537.36")).isEmpty();
        assertThat(SystemCheckService.browser("Mozilla/5.0 (Windows NT 10.0; rv:133.0) Gecko/20100101 Firefox/133.0"))
                .isEmpty();
        assertThat(SystemCheckService.browser("Mozilla/5.0 Chrome/142.0 Safari/537.36 OPR/120.0")).isEmpty();
        assertThat(SystemCheckService.browser(null)).isEmpty();
    }

    @Test
    @DisplayName("§5.6: required steps follow the capabilities (webcam → camera + baseline, consent when any media is used)")
    void requiredSteps() {
        assertThat(SystemCheckService.requiredSteps(CapabilitySet.of(Set.of())))
                .containsExactly(CheckStep.BROWSER, CheckStep.NETWORK, CheckStep.CLOCK, CheckStep.DISPLAYS);
        assertThat(SystemCheckService.requiredSteps(CapabilitySet.of(Set.of(ProctoringCapability.LOCKDOWN,
                ProctoringCapability.WEBCAM_REQUIRED, ProctoringCapability.SCREEN_SHARE_REQUIRED))))
                .containsExactly(CheckStep.BROWSER, CheckStep.NETWORK, CheckStep.CLOCK, CheckStep.DISPLAYS,
                        CheckStep.WEBCAM, CheckStep.SCREEN_SHARE, CheckStep.CONSENT, CheckStep.BASELINE,
                        CheckStep.FULLSCREEN);
    }

    @Test
    @DisplayName("ATT-9: receipt IDs are R-XXXX-XXXX-XXXX in Crockford base32")
    void receipts() {
        assertThat(new Receipts().next()).matches("R(-[0-9A-HJKMNP-TV-Z]{4}){3}");
    }

    @Test
    @DisplayName("§6.3: attempt-event pushes map lifecycle kinds; extensions surface as TIME_UPDATED")
    void pushTypes() {
        assertThat(AttemptNotifications.pushType(
                com.examplatform.shared.events.attempt.AttemptLifecycleEvent.Kind.EXTENDED)).contains("TIME_UPDATED");
        assertThat(AttemptNotifications.pushType(
                com.examplatform.shared.events.attempt.AttemptLifecycleEvent.Kind.STARTED)).isEmpty();
    }
}
