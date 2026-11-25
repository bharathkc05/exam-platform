package com.examplatform.proctoring.application;

import com.examplatform.delivery.api.AttemptContext;
import com.examplatform.delivery.api.AttemptQueryFacade;
import com.examplatform.proctoring.domain.FlagCode;
import com.examplatform.proctoring.persistence.RiskFlagDao;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.Topics;
import com.examplatform.shared.events.proctoring.FlagRaised;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.OutboxWriter;
import com.examplatform.shared.ratelimit.RateLimitPolicy;
import com.examplatform.shared.ratelimit.RateLimiter;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Browser telemetry ingestion (PRD LCK-1..8, WMK-3, FLG-1; ARCHITECTURE §6.2): the client sends debounced flags in
 * batches; each is stored once per (batchId, seq) and published to {@code proctoring.telemetry.flagged} for risk
 * scoring and alerts. Flags never change marks or attempt state (FLG-4). Only codes a browser may observe, of the
 * delivered phase, are accepted; server-observed codes are refused.
 */
@Service
public class TelemetryService {

    static final int MAX_FLAGS = 50;
    static final int MAX_DETAILS = 8;
    static final int MAX_DETAIL_LENGTH = 200;
    /** Client clocks are informational (F6); reject absurd ones rather than store them. */
    static final Duration CLIENT_CLOCK_TOLERANCE = Duration.ofDays(1);

    /** One debounced client flag (LCK-8: merged repeats carry count and total duration). */
    public record ClientFlag(int seq, String code, Instant clientTime, long durationMs, int count,
                             Map<String, String> details) {
    }

    private final AttemptQueryFacade attempts;
    private final RiskFlagDao flags;
    private final OutboxWriter outbox;
    private final RateLimiter rateLimiter;
    private final UuidV7 ids;
    private final JsonMapper json;
    private final Clock clock;
    private final int phase;

    TelemetryService(AttemptQueryFacade attempts, RiskFlagDao flags, OutboxWriter outbox, RateLimiter rateLimiter,
                     UuidV7 ids, JsonMapper json, Clock clock, @Value("${app.platform.phase:P1}") String phase) {
        this.attempts = attempts;
        this.flags = flags;
        this.outbox = outbox;
        this.rateLimiter = rateLimiter;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
        this.phase = Integer.parseInt(phase.substring(1));
    }

    /** @return the number of newly stored flags (0 for a retried batch, or for an attempt that has ended) */
    @Transactional
    public int ingest(CurrentUser user, UUID attemptId, UUID batchId, List<ClientFlag> batch) {
        AttemptContext attempt = attempts.context(attemptId)
                .filter(a -> a.userId().equals(user.userId()))
                .orElseThrow(() -> ApiException.notFound("Attempt not found"));
        if (batch.size() > MAX_FLAGS) {
            throw invalid("At most " + MAX_FLAGS + " flags per batch");
        }
        rateLimiter.check(RateLimitPolicy.TELEMETRY, attemptId.toString());
        if (!attempt.running()) {
            return 0; // late telemetry from a closing tab: nothing left to monitor
        }
        Instant now = clock.instant();
        int stored = 0;
        for (ClientFlag flag : batch) {
            FlagCode code = parse(flag.code());
            Map<String, String> details = sanitize(flag.details());
            Instant clientTime = flag.clientTime() != null
                    && Duration.between(flag.clientTime(), now).abs().compareTo(CLIENT_CLOCK_TOLERANCE) < 0
                    ? flag.clientTime() : null;
            long duration = Math.max(0, Math.min(flag.durationMs(), Duration.ofHours(24).toMillis()));
            int count = Math.max(1, Math.min(flag.count(), 10_000));
            UUID flagId = ids.next();
            boolean inserted = flags.insert(new RiskFlagDao.NewFlag(flagId, attemptId, attempt.examId(), code.name(),
                    code.severity().name(), code.weight(), FlagRaised.SOURCE_CLIENT, batchId, flag.seq(), clientTime,
                    now, duration, count, json.writeValueAsString(details)));
            if (inserted) {
                FlagRaised event = new FlagRaised(attemptId, attempt.examId(), user.userId(), code.name(),
                        FlagRaised.SOURCE_CLIENT, now, clientTime, duration, count, details, flagId);
                outbox.append(Topics.TELEMETRY_FLAGGED, attemptId.toString(), "RiskFlag",
                        new EventEnvelope<>(ids.next(), FlagRaised.TYPE, 1, now, attemptId, null, event));
                stored++;
            }
        }
        return stored;
    }

    private FlagCode parse(String raw) {
        FlagCode code;
        try {
            code = FlagCode.valueOf(raw);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw invalid("Unknown flag code");
        }
        if (!code.clientReportable() || code.phase() > phase) {
            throw invalid("Flag code " + code + " cannot be reported by the client");
        }
        return code;
    }

    /** Invariant 11: small facts only (e.g. a key name or display count), bounded in size. */
    private static Map<String, String> sanitize(Map<String, String> details) {
        Map<String, String> clean = new LinkedHashMap<>();
        if (details == null) {
            return clean;
        }
        details.entrySet().stream()
                .filter(e -> e.getKey() != null && e.getKey().matches("[a-zA-Z]{1,32}") && e.getValue() != null)
                .limit(MAX_DETAILS)
                .forEach(e -> clean.put(e.getKey(), e.getValue().length() > MAX_DETAIL_LENGTH
                        ? e.getValue().substring(0, MAX_DETAIL_LENGTH) : e.getValue()));
        return clean;
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED, detail);
    }
}
