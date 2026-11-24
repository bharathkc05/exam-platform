package com.examplatform.shared.security;

import java.security.Principal;
import java.time.Clock;
import java.util.List;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Authenticates and authorizes inbound STOMP frames (PRD AUTH-3/4, ARCHITECTURE §6.3, §6.4.5).
 *
 * <ul>
 *   <li>CONNECT requires the user authenticated by the cookie-JWT HTTP handshake.</li>
 *   <li>SUBSCRIBE/SEND re-check the access-token expiry; an expired session must reconnect after refresh.</li>
 *   <li>Destinations are default-deny unless a {@link StompDestinationAuthorizer} grants them.</li>
 * </ul>
 */
@Component
public class StompAuthInterceptor implements ChannelInterceptor {

    static final String USER_QUEUE_PREFIX = "/user/queue/";

    private final List<StompDestinationAuthorizer> authorizers;
    private final Clock clock;

    StompAuthInterceptor(List<StompDestinationAuthorizer> authorizers, Clock clock) {
        this.authorizers = List.copyOf(authorizers);
        this.clock = clock;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }
        StompCommand command = accessor.getCommand();
        switch (command) {
            case CONNECT, STOMP -> currentUser(accessor.getUser());
            case SUBSCRIBE, SEND -> authorize(command, accessor.getDestination(), currentUser(accessor.getUser()));
            default -> {
                // DISCONNECT, UNSUBSCRIBE, ACK, NACK, BEGIN, COMMIT, ABORT carry no new authority.
            }
        }
        return message;
    }

    private CurrentUser currentUser(Principal principal) {
        if (principal instanceof Authentication auth && auth.getPrincipal() instanceof CurrentUser user) {
            if (!clock.instant().isBefore(user.tokenExpiresAt())) {
                throw new MessageDeliveryException("TOKEN_EXPIRED");
            }
            return user;
        }
        throw new MessageDeliveryException("UNAUTHENTICATED");
    }

    private void authorize(StompCommand command, String destination, CurrentUser user) {
        if (destination == null) {
            throw new MessageDeliveryException("FORBIDDEN");
        }
        if (command == StompCommand.SUBSCRIBE && destination.startsWith(USER_QUEUE_PREFIX)) {
            return;
        }
        for (StompDestinationAuthorizer authorizer : authorizers) {
            if (authorizer.supports(destination)) {
                if (authorizer.authorize(command, destination, user)) {
                    return;
                }
                break;
            }
        }
        throw new MessageDeliveryException("FORBIDDEN");
    }
}
