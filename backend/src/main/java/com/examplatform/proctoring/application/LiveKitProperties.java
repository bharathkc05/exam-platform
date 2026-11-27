package com.examplatform.proctoring.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * LiveKit SFU access (ARCHITECTURE §6.5). Without a key and a secret of at least 32 characters, live proctoring is
 * unavailable and the token endpoints answer 503; exams still run (LIV-6: streaming is best-effort).
 *
 * @param publicUrl signaling URL browsers connect to, e.g. {@code wss://live.exam.localhost}
 * @param tokenTtl  join token lifetime; clients fetch a fresh token for every (re)connect and LiveKit refreshes it
 *                  while connected, so a short TTL makes access end soon after the attempt does (LIV-1)
 */
@ConfigurationProperties("app.livekit")
record LiveKitProperties(@DefaultValue("wss://live.exam.localhost") String publicUrl,
                         @DefaultValue("") String apiKey,
                         @DefaultValue("") String apiSecret,
                         @DefaultValue("PT10M") Duration tokenTtl) {

    boolean configured() {
        return !apiKey.isBlank() && apiSecret.length() >= 32;
    }
}
