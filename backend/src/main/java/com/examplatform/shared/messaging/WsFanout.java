package com.examplatform.shared.messaging;

import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The only way to push a STOMP message to clients (AD-9, CLAUDE.md §5 Messaging). Publishes to the Redis
 * channel {@code ws:fanout}; every node's {@link WsFanoutListener} delivers it to its own local sessions.
 * If Redis is unavailable, delivery degrades to this node's sessions only (ARCHITECTURE §7.3).
 */
@Component
public class WsFanout {

    static final String CHANNEL = "ws:fanout";
    private static final Logger log = LoggerFactory.getLogger(WsFanout.class);

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final WsLocalDelivery localDelivery;

    WsFanout(StringRedisTemplate redis, JsonMapper json, WsLocalDelivery localDelivery) {
        this.redis = redis;
        this.json = json;
        this.localDelivery = localDelivery;
    }

    /** Broadcast to a topic destination, e.g. {@code /topic/exams/{examId}/alerts}. */
    public void publish(String destination, Object payload) {
        send(new WsMessage(destination, null, json.valueToTree(payload)));
    }

    /** Deliver to one user's queue, e.g. {@code /queue/attempt-events} for userId. */
    public void publishToUser(String userId, String destination, Object payload) {
        Objects.requireNonNull(userId, "userId");
        send(new WsMessage(destination, userId, json.valueToTree(payload)));
    }

    private void send(WsMessage message) {
        try {
            redis.convertAndSend(CHANNEL, json.writeValueAsString(message));
        } catch (RuntimeException e) {
            log.warn("WS fan-out via Redis failed; delivering to local sessions only (destination {})",
                    message.destination());
            localDelivery.deliver(message);
        }
    }

    /** Wire format on the {@code ws:fanout} channel. */
    record WsMessage(String destination, String userId, JsonNode payload) {
        WsMessage {
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(payload, "payload");
            if (!destination.startsWith("/topic/") && !destination.startsWith("/queue/")) {
                throw new IllegalArgumentException("destination must start with /topic/ or /queue/: " + destination);
            }
        }
    }
}
