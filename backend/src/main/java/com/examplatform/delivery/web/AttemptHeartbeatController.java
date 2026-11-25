package com.examplatform.delivery.web;

import com.examplatform.delivery.application.AttemptService;
import com.examplatform.delivery.application.AttemptViews;
import com.examplatform.shared.messaging.WsFanout;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.security.StompDestinationAuthorizer;
import com.examplatform.shared.web.ApiException;
import java.security.Principal;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Controller;

/**
 * The 15 s attempt heartbeat over STOMP (ARCHITECTURE §4.1, §6.3; PRD AUTH-6, ATT-4): renews the session lock and
 * acks with server time and deadlines on {@code /user/queue/heartbeat-ack}. The ack echoes the sender's
 * {@code clientInstanceId}, because user queues reach every tab of the user. Media/fullscreen fields are consumed by
 * proctoring from P2/P4.
 */
@Controller
class AttemptHeartbeatController {

    static final String ACK_DESTINATION = "/queue/heartbeat-ack";
    private static final Logger log = LoggerFactory.getLogger(AttemptHeartbeatController.class);

    /** ARCHITECTURE §6.3 heartbeat payload. */
    record Heartbeat(String clientInstanceId, long seq, Long clientTime, Boolean fullscreen, Boolean visible,
                     Boolean isExtended) {
    }

    private final AttemptService attempts;
    private final WsFanout fanout;

    AttemptHeartbeatController(AttemptService attempts, WsFanout fanout) {
        this.attempts = attempts;
        this.fanout = fanout;
    }

    @MessageMapping("/attempts/{attemptId}/heartbeat")
    void heartbeat(@DestinationVariable UUID attemptId, @Payload Heartbeat heartbeat, Principal principal) {
        if (!(principal instanceof Authentication auth && auth.getPrincipal() instanceof CurrentUser user)) {
            return;
        }
        String instance = heartbeat.clientInstanceId() == null ? ""
                : heartbeat.clientInstanceId().substring(0, Math.min(64, heartbeat.clientInstanceId().length()));
        try {
            AttemptViews.HeartbeatAck ack = attempts.heartbeat(user, attemptId, instance, heartbeat.seq());
            fanout.publishToUser(user.getName(), ACK_DESTINATION, ack);
        } catch (ApiException e) {
            log.debug("Heartbeat for attempt {} ignored: {}", attemptId, e.code());
        }
    }

    /** SEND to {@code /app/attempts/**} is for STUDENTs; attempt ownership is checked by the service. */
    @Component
    static class AttemptDestinations implements StompDestinationAuthorizer {

        @Override
        public boolean supports(String destination) {
            return destination.startsWith("/app/attempts/");
        }

        @Override
        public boolean authorize(StompCommand command, String destination, CurrentUser user) {
            return command == StompCommand.SEND && user.role() == Role.STUDENT;
        }
    }
}
