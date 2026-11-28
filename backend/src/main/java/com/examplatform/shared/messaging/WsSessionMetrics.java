package com.examplatform.shared.messaging;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

/** {@code ws.sessions}: STOMP sessions connected to this node (PRD NFR-11, ARCHITECTURE §7.4). */
@Component
class WsSessionMetrics {

    private final Set<String> sessions = ConcurrentHashMap.newKeySet();

    WsSessionMetrics(MeterRegistry meters) {
        Gauge.builder("ws.sessions", sessions, Set::size)
                .description("Connected STOMP sessions on this node")
                .register(meters);
    }

    @EventListener
    void connected(SessionConnectedEvent event) {
        String id = SimpMessageHeaderAccessor.getSessionId(event.getMessage().getHeaders());
        if (id != null) {
            sessions.add(id);
        }
    }

    /** May fire more than once per session; removing is idempotent. */
    @EventListener
    void disconnected(SessionDisconnectEvent event) {
        sessions.remove(event.getSessionId());
    }
}
