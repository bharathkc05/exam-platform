package com.examplatform.shared.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.shared.ids.UuidV7;
import com.examplatform.support.IntegrationTestSupport;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class ProcessedEventGuardIT extends IntegrationTestSupport {

    @Autowired ProcessedEventGuard guard;
    @Autowired TransactionTemplate tx;
    @Autowired UuidV7 ids;

    @Test
    @DisplayName("Invariant 8 / AD-12: an event is processed once per consumer group")
    void firstTimeOnlyOnce() {
        UUID eventId = ids.next();
        assertThat(firstTime("grading", eventId)).isTrue();
        assertThat(firstTime("grading", eventId)).isFalse();
        assertThat(firstTime("notifier", eventId)).as("other group").isTrue();
    }

    @Test
    @DisplayName("Invariant 8: if the consumer's effect rolls back, the redelivery is processed again")
    void markerRollsBackWithEffect() {
        UUID eventId = ids.next();
        tx.executeWithoutResult(s -> {
            assertThat(guard.firstTime("grading", eventId)).isTrue();
            s.setRollbackOnly();
        });
        assertThat(firstTime("grading", eventId)).isTrue();
    }

    private boolean firstTime(String group, UUID eventId) {
        Boolean result = tx.execute(s -> guard.firstTime(group, eventId));
        return Boolean.TRUE.equals(result);
    }
}
