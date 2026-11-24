package com.examplatform.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import testsupport.MutableClock;

class StompAuthInterceptorTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00Z"));
    private final CurrentUser student = new CurrentUser(UUID.randomUUID(), Role.STUDENT, "sid",
            clock.instant().plus(Duration.ofMinutes(15)));

    private final StompDestinationAuthorizer examTopics = new StompDestinationAuthorizer() {
        @Override
        public boolean supports(String destination) {
            return destination.startsWith("/topic/exams/");
        }

        @Override
        public boolean authorize(StompCommand command, String destination, CurrentUser user) {
            return user.role() == Role.PROCTOR;
        }
    };

    private final StompAuthInterceptor interceptor = new StompAuthInterceptor(List.of(examTopics), clock);

    @Test
    @DisplayName("AUTH-3: CONNECT without an authenticated handshake is rejected")
    void connectRequiresAuthentication() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, null, null), null))
                .isInstanceOf(MessageDeliveryException.class).hasMessageContaining("UNAUTHENTICATED");
    }

    @Test
    @DisplayName("AUTH-3: CONNECT with the cookie-authenticated user is accepted")
    void connectWithUser() {
        Message<?> message = frame(StompCommand.CONNECT, null, student);
        assertThat(interceptor.preSend(message, null)).isSameAs(message);
    }

    @Test
    @DisplayName("ARCH §6.3: user-queue subscriptions are allowed for any authenticated user")
    void userQueueAllowed() {
        Message<?> message = frame(StompCommand.SUBSCRIBE, "/user/queue/attempt-events", student);
        assertThat(interceptor.preSend(message, null)).isSameAs(message);
    }

    @Test
    @DisplayName("AUTH-4: destinations no authorizer supports are denied by default")
    void defaultDeny() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SEND, "/app/anything", student), null))
                .isInstanceOf(MessageDeliveryException.class).hasMessageContaining("FORBIDDEN");
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/other", student), null))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    @DisplayName("AUTH-4: a supporting authorizer decides; a student cannot subscribe to proctor topics")
    void authorizerDecides() {
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, "/topic/exams/e1/alerts", student), null))
                .isInstanceOf(MessageDeliveryException.class);
        CurrentUser proctor = new CurrentUser(UUID.randomUUID(), Role.PROCTOR, "sid", student.tokenExpiresAt());
        Message<?> allowed = frame(StompCommand.SUBSCRIBE, "/topic/exams/e1/alerts", proctor);
        assertThat(interceptor.preSend(allowed, null)).isSameAs(allowed);
    }

    @Test
    @DisplayName("ARCH §6.4.5: frames after access-token expiry are rejected so the client refreshes and reconnects")
    void expiredTokenRejected() {
        clock.advance(Duration.ofMinutes(15));
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, "/user/queue/attempt-events", student), null))
                .isInstanceOf(MessageDeliveryException.class).hasMessageContaining("TOKEN_EXPIRED");
    }

    private static Message<?> frame(StompCommand command, String destination, CurrentUser user) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        if (destination != null) {
            accessor.setDestination(destination);
        }
        if (user != null) {
            accessor.setUser(UsernamePasswordAuthenticationToken.authenticated(user, null, List.of()));
        }
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
