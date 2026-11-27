package com.examplatform.proctoring.web;

import com.examplatform.proctoring.application.LiveService;
import com.examplatform.proctoring.application.LiveViews;
import com.examplatform.shared.security.PublicPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * LiveKit webhooks (ARCHITECTURE §6.2): unauthenticated by cookie, authenticated by LiveKit's body-hash signature;
 * anything unsigned or mis-signed gets 401 and changes nothing. Reachable only from the backend network in
 * production (the proxy blocks {@code /internal/*}).
 */
@RestController
class LiveKitWebhookController {

    static final String PATH = "/internal/livekit/webhook";
    private static final Logger log = LoggerFactory.getLogger(LiveKitWebhookController.class);

    private final LiveService live;
    private final JsonMapper json;

    LiveKitWebhookController(LiveService live, JsonMapper json) {
        this.live = live;
        this.json = json;
    }

    @PostMapping(path = PATH, consumes = {"application/webhook+json", "application/json"})
    ResponseEntity<Void> receive(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                 @RequestBody byte[] body) {
        if (!live.webhookSigned(authorization, body)) {
            return ResponseEntity.status(401).build();
        }
        LiveViews.WebhookEvent event;
        try {
            event = json.readValue(body, LiveViews.WebhookEvent.class);
        } catch (JacksonException e) {
            log.warn("Ignoring unreadable LiveKit webhook ({})", e.getClass().getSimpleName());
            return ResponseEntity.ok().build();
        }
        live.onWebhook(event);
        return ResponseEntity.ok().build();
    }

    @Configuration(proxyBeanMethods = false)
    static class WebhookPaths {
        @Bean
        PublicPaths liveKitWebhookPath() {
            return PublicPaths.of(PATH);
        }
    }
}
