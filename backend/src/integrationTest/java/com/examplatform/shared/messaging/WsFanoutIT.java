package com.examplatform.shared.messaging;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.examplatform.support.IntegrationTestSupport;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** AD-9: pushes travel through Redis pub/sub and are delivered by each node to its local sessions. */
class WsFanoutIT extends IntegrationTestSupport {

    @Autowired WsFanout fanout;
    @MockitoSpyBean WsLocalDelivery localDelivery;

    @Test
    @DisplayName("NFR-2 / AC-18: a user-targeted push reaches local delivery through ws:fanout")
    void userPushRoundTripsThroughRedis() {
        fanout.publishToUser("user-42", "/queue/attempt-events", Map.of("type", "PAUSED"));

        verify(localDelivery, timeout(5_000)).deliver(argThat(m ->
                "user-42".equals(m.userId())
                        && "/queue/attempt-events".equals(m.destination())
                        && "PAUSED".equals(m.payload().get("type").asString())));
    }

    @Test
    @DisplayName("AD-9: topic broadcasts carry no user and keep their destination")
    void topicBroadcast() {
        fanout.publish("/topic/exams/e1/alerts", Map.of("code", "TAB_SWITCH"));

        verify(localDelivery, timeout(5_000)).deliver(argThat(m ->
                m.userId() == null && "/topic/exams/e1/alerts".equals(m.destination())));
    }
}
