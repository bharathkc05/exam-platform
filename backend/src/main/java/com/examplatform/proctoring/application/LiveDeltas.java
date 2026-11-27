package com.examplatform.proctoring.application;

import com.examplatform.shared.messaging.WsFanout;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Tile deltas on {@code /topic/exams/{examId}/live} (ARCHITECTURE §6.3), sent through {@link WsFanout} (AD-9) only
 * after the surrounding transaction commits, so proctors never see a change that was rolled back. Deltas carry IDs,
 * states and flags, never names.
 */
@Component
class LiveDeltas {

    private final WsFanout fanout;

    LiveDeltas(WsFanout fanout) {
        this.fanout = fanout;
    }

    static String topic(UUID examId) {
        return "/topic/exams/" + examId + "/live";
    }

    void push(UUID examId, LiveViews.Delta delta) {
        Runnable send = () -> fanout.publish(topic(examId), delta);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }
}
