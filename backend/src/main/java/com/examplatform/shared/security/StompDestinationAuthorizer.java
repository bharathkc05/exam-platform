package com.examplatform.shared.security;

import org.springframework.messaging.simp.stomp.StompCommand;

/**
 * Module-provided authorization for STOMP SUBSCRIBE/SEND destinations (ARCHITECTURE §6.3). The interceptor
 * denies any destination that no authorizer {@link #supports supports}; {@code /user/queue/**} subscriptions
 * are always allowed because Spring scopes them to the subscriber.
 */
public interface StompDestinationAuthorizer {

    boolean supports(String destination);

    boolean authorize(StompCommand command, String destination, CurrentUser user);
}
