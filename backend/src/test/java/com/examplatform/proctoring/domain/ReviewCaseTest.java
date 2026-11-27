package com.examplatform.proctoring.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.examplatform.shared.events.proctoring.ReviewCaseEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReviewCaseTest {

    private static final Instant T = Instant.parse("2026-12-01T10:00:00Z");
    private static final UUID REVIEWER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    private static ReviewCase open() {
        ReviewCase c = ReviewCase.open(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Band.MEDIUM, 3, null, T);
        c.drainEvents();
        return c;
    }

    @Test
    @DisplayName("REV-1 / §7.3: a new case is OPEN and published as OPENED")
    void opened() {
        ReviewCase c = ReviewCase.open(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Band.HIGH, 1, null, T);
        assertThat(c.status()).isEqualTo(ReviewCase.Status.OPEN);
        assertThat(c.drainEvents()).singleElement().extracting(ReviewCaseEvent::kind).isEqualTo(ReviewCaseEvent.Kind.OPENED);
    }

    @Test
    @DisplayName("REV-4: OPEN → IN_REVIEW by one reviewer; others cannot claim it; release returns it to the queue")
    void claimAndRelease() {
        ReviewCase c = open();
        c.claim(REVIEWER, T);
        assertThat(c.status()).isEqualTo(ReviewCase.Status.IN_REVIEW);
        assertThatThrownBy(() -> c.claim(OTHER, T)).isInstanceOf(ReviewRuleViolation.class);
        c.claim(REVIEWER, T.plusSeconds(60)); // re-claim refreshes activity
        c.release(T.plusSeconds(90));
        assertThat(c.status()).isEqualTo(ReviewCase.Status.OPEN);
        assertThat(c.claimedBy()).isNull();
    }

    @Test
    @DisplayName("REV-4: a claimed case without activity for 30 minutes is released automatically")
    void staleClaim() {
        ReviewCase c = open();
        c.claim(REVIEWER, T);
        assertThat(c.releaseIfStale(T.plus(Duration.ofMinutes(29)))).isFalse();
        assertThat(c.releaseIfStale(T.plus(Duration.ofMinutes(30)))).isTrue();
        assertThat(c.status()).isEqualTo(ReviewCase.Status.OPEN);
    }

    @Test
    @DisplayName("REV-5: only the claimant resolves, with a mandatory note; INVALIDATED needs examiner/admin rights")
    void resolve() {
        ReviewCase c = open();
        assertThatThrownBy(() -> c.resolve(ReviewCase.Outcome.CLEARED, "ok", REVIEWER, false, T))
                .as("must be claimed first").isInstanceOf(ReviewRuleViolation.class);
        c.claim(REVIEWER, T);
        assertThatThrownBy(() -> c.resolve(ReviewCase.Outcome.CLEARED, "ok", OTHER, true, T)).isInstanceOf(ReviewRuleViolation.class);
        assertThatThrownBy(() -> c.resolve(ReviewCase.Outcome.CLEARED, " ", REVIEWER, true, T)).isInstanceOf(ReviewRuleViolation.class);
        assertThatThrownBy(() -> c.resolve(ReviewCase.Outcome.INVALIDATED, "copying", REVIEWER, false, T))
                .isInstanceOf(ReviewRuleViolation.class);

        c.resolve(ReviewCase.Outcome.INVALIDATED, "copying", REVIEWER, true, T);
        assertThat(c.status()).isEqualTo(ReviewCase.Status.RESOLVED);
        assertThat(c.drainEvents()).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(ReviewCaseEvent.Kind.RESOLVED);
            assertThat(e.outcome()).isEqualTo("INVALIDATED");
        });
    }

    @Test
    @DisplayName("REV-5: a proctor's INVALIDATED recommendation escalates the case back to the queue for the exam owner")
    void escalate() {
        ReviewCase c = open();
        c.claim(REVIEWER, T);
        c.escalate(REVIEWER, T);
        assertThat(c.escalated()).isTrue();
        assertThat(c.status()).isEqualTo(ReviewCase.Status.OPEN);
    }

    @Test
    @DisplayName("§7.3: ADMIN reopens a resolved case into IN_REVIEW; band changes are published")
    void reopenAndBand() {
        ReviewCase c = open();
        assertThat(c.refresh(Band.MEDIUM, 4, T)).isFalse();
        assertThat(c.refresh(Band.HIGH, 5, T)).isTrue();
        c.claim(REVIEWER, T);
        c.resolve(ReviewCase.Outcome.CLEARED, "fine", REVIEWER, false, T);
        c.drainEvents();

        c.reopen(OTHER, T.plusSeconds(10));
        assertThat(c.status()).isEqualTo(ReviewCase.Status.IN_REVIEW);
        assertThat(c.outcome()).isNull();
        assertThat(c.claimedBy()).isEqualTo(OTHER);
        assertThat(c.drainEvents()).singleElement().extracting(ReviewCaseEvent::kind).isEqualTo(ReviewCaseEvent.Kind.REOPENED);
        assertThatThrownBy(() -> open().reopen(OTHER, T)).isInstanceOf(ReviewRuleViolation.class);
    }
}
