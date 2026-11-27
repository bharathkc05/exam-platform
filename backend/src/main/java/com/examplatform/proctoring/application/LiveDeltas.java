package com.examplatform.proctoring.application;

import com.examplatform.shared.messaging.WsFanout;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Live pushes (ARCHITECTURE §6.3) through {@link WsFanout} (AD-9), sent only after the surrounding transaction
 * commits so nobody sees a change that was rolled back: tile deltas, alerts and raised hands on exam topics (IDs,
 * states and codes, never names), and warnings or messages on the candidate's own queue.
 */
@Component
class LiveDeltas {

    static final String CANDIDATE_EVENTS = "/queue/attempt-events";

    private final WsFanout fanout;

    LiveDeltas(WsFanout fanout) {
        this.fanout = fanout;
    }

    static String topic(UUID examId) {
        return "/topic/exams/" + examId + "/live";
    }

    static String alerts(UUID examId) {
        return "/topic/exams/" + examId + "/alerts";
    }

    static String hands(UUID examId) {
        return "/topic/exams/" + examId + "/hands";
    }

    void push(UUID examId, LiveViews.Delta delta) {
        afterCommit(() -> fanout.publish(topic(examId), delta));
    }

    void toTopic(String destination, Object payload) {
        afterCommit(() -> fanout.publish(destination, payload));
    }

    void toCandidate(UUID userId, Object payload) {
        afterCommit(() -> fanout.publishToUser(userId.toString(), CANDIDATE_EVENTS, payload));
    }

    private static void afterCommit(Runnable send) {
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
