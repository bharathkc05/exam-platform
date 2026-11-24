package com.examplatform.shared.messaging;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

/** Delivers a fan-out message to the STOMP sessions connected to this node. */
@Component
class WsLocalDelivery {

    private final SimpMessagingTemplate messagingTemplate;

    WsLocalDelivery(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    void deliver(WsFanout.WsMessage message) {
        if (message.userId() == null) {
            messagingTemplate.convertAndSend(message.destination(), message.payload());
        } else {
            messagingTemplate.convertAndSendToUser(message.userId(), message.destination(), message.payload());
        }
    }
}
