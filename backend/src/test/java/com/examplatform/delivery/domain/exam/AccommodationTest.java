package com.examplatform.delivery.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AccommodationTest {

    private static final Duration HOUR = Duration.ofHours(1);

    @Test
    @DisplayName("USR-4 / ACC-1: profile defaults pre-fill extra time as a share of the duration")
    void defaults() {
        Accommodation acc = Accommodation.fromDefaults(25, true, HOUR);
        assertThat(acc.extraSeconds()).isEqualTo(900);
        assertThat(acc.accessibilityMode()).isTrue();
        assertThat(Accommodation.fromDefaults(250, false, HOUR).extraSeconds()).isEqualTo(3600);
    }

    @Test
    @DisplayName("ACC-1 / P1-AC9: extra time is at most +100%; +25% scales durations by 1.25")
    void bounds() {
        new Accommodation(3600, false, null).requireWithin(HOUR);
        assertThatThrownBy(() -> new Accommodation(3601, false, null).requireWithin(HOUR))
                .isInstanceOf(ExamRuleViolation.class);
        assertThat(new Accommodation(900, false, null).timeFactor(HOUR)).isEqualTo(1.25);
    }

    @Test
    @DisplayName("ACC-4: after the attempt starts, only extra-time increases are allowed")
    void changesAfterStart() {
        Accommodation before = new Accommodation(600, false, null);
        new Accommodation(300, true, null).requireAllowedChange(before, false);
        new Accommodation(900, false, "more time").requireAllowedChange(before, true);
        assertThatThrownBy(() -> new Accommodation(300, false, null).requireAllowedChange(before, true))
                .isInstanceOf(ExamRuleViolation.class);
        assertThatThrownBy(() -> new Accommodation(600, true, null).requireAllowedChange(before, true))
                .isInstanceOf(ExamRuleViolation.class);
    }
}
