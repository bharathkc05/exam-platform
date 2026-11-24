package com.examplatform.shared.messaging;

import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import tools.jackson.databind.json.JsonMapper;

/** Subscribes this node to {@code ws:fanout} and hands each message to its local STOMP sessions (AD-9). */
@Configuration(proxyBeanMethods = false)
class WsFanoutListener implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(WsFanoutListener.class);

    private final JsonMapper json;
    private final WsLocalDelivery localDelivery;

    WsFanoutListener(JsonMapper json, WsLocalDelivery localDelivery) {
        this.json = json;
        this.localDelivery = localDelivery;
    }

    @Bean
    RedisMessageListenerContainer wsFanoutListenerContainer(RedisConnectionFactory connectionFactory) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(this, new ChannelTopic(WsFanout.CHANNEL));
        return container;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            var wsMessage = json.readValue(new String(message.getBody(), StandardCharsets.UTF_8), WsFanout.WsMessage.class);
            localDelivery.deliver(wsMessage);
        } catch (RuntimeException e) {
            log.error("Dropping malformed ws:fanout message", e);
        }
    }
}
