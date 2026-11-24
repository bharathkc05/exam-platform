package com.examplatform.shared.messaging;

import com.examplatform.shared.security.StompAuthInterceptor;
import com.examplatform.shared.security.WebSecurityProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * STOMP over native WebSocket at {@code /ws} (ARCHITECTURE §6.3): per-node simple broker for {@code /topic}
 * and {@code /queue}, application prefix {@code /app}, user prefix {@code /user}, 10 s/10 s heartbeats.
 * Cross-node delivery goes through {@link WsFanout} (AD-9). The handshake enforces the Origin allow-list,
 * which is the WebSocket equivalent of CSRF protection.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSocketMessageBroker
class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final long[] HEARTBEAT_MILLIS = {10_000, 10_000};

    private final StompAuthInterceptor authInterceptor;
    private final WebSecurityProperties webProps;
    private final TaskScheduler brokerScheduler;

    WebSocketConfig(StompAuthInterceptor authInterceptor, WebSecurityProperties webProps,
                    @Lazy @Qualifier("messageBrokerTaskScheduler") TaskScheduler brokerScheduler) {
        this.authInterceptor = authInterceptor;
        this.webProps = webProps;
        this.brokerScheduler = brokerScheduler;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws").setAllowedOrigins(webProps.publicOrigin());
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(HEARTBEAT_MILLIS)
                .setTaskScheduler(brokerScheduler);
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(authInterceptor);
    }
}
