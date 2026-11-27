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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * HEARTBEAT_LOST (PRD FLG-2): three consecutive missed 15 s heartbeats of an IN_PROGRESS attempt, read from the
 * {@code hb:attempts} ZSET that delivery maintains (ARCHITECTURE §5.3). Raised once per silence: a new flag only if
 * none was raised since the last heartbeat. Waits 60 s after start so a Redis or app restart does not flag everyone
 * (§5.3 startup grace). Ended attempts left in the set are removed.
 */
@Service
public class HeartbeatMonitor {

    static final String HEARTBEATS = "hb:attempts";
    static final Duration SILENCE = Duration.ofSeconds(45);
    static final Duration STARTUP_GRACE = Duration.ofSeconds(60);
    private static final Logger log = LoggerFactory.getLogger(HeartbeatMonitor.class);

    private final StringRedisTemplate redis;
    private final AttemptQueryFacade attempts;
    private final RiskFlagDao flags;
    private final RiskService risk;
    private final OutboxWriter outbox;
    private final TransactionTemplate tx;
    private final UuidV7 ids;
    private final JsonMapper json;
    private final Clock clock;
    private final Instant startedAt;

    HeartbeatMonitor(StringRedisTemplate redis, AttemptQueryFacade attempts, RiskFlagDao flags, RiskService risk,
                     OutboxWriter outbox, TransactionTemplate tx, UuidV7 ids, JsonMapper json, Clock clock) {
        this.redis = redis;
        this.attempts = attempts;
        this.flags = flags;
        this.risk = risk;
        this.outbox = outbox;
        this.tx = tx;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
        this.startedAt = clock.instant();
    }

    /** @return the number of HEARTBEAT_LOST flags raised */
    public int scan(Instant now) {
        if (now.isBefore(startedAt.plus(STARTUP_GRACE))) {
            return 0;
        }
        Set<ZSetOperations.TypedTuple<String>> silent;
        try {
            silent = redis.opsForZSet().rangeByScoreWithScores(HEARTBEATS, 0, now.minus(SILENCE).toEpochMilli());
        } catch (RuntimeException e) {
            log.warn("Heartbeat set unavailable ({}); skipping this scan", e.getClass().getSimpleName());
            return 0;
        }
        int raised = 0;
        for (ZSetOperations.TypedTuple<String> entry : silent == null ? Set.<ZSetOperations.TypedTuple<String>>of() : silent) {
            if (entry.getValue() == null || entry.getScore() == null) {
                continue;
            }
            UUID attemptId = UUID.fromString(entry.getValue());
            Instant lastBeat = Instant.ofEpochMilli(entry.getScore().longValue());
            Optional<AttemptContext> context = attempts.context(attemptId);
            if (context.isEmpty() || !context.get().running()) {
                redis.opsForZSet().remove(HEARTBEATS, entry.getValue());
                continue;
            }
            if (!"IN_PROGRESS".equals(context.get().state())) {
                continue; // paused attempts are not expected to be active
            }
            if (raise(context.get(), lastBeat, now)) {
                raised++;
            }
        }
        return raised;
    }

    private boolean raise(AttemptContext attempt, Instant lastBeat, Instant now) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            Optional<Instant> previous = flags.latest(attempt.attemptId(), FlagCode.HEARTBEAT_LOST.name());
            if (previous.isPresent() && previous.get().isAfter(lastBeat)) {
                return false; // already raised for this silence
            }
            UUID flagId = ids.next();
            long silenceMs = Duration.between(lastBeat, now).toMillis();
            FlagCode code = FlagCode.HEARTBEAT_LOST;
            Map<String, String> details = Map.of("lastHeartbeat", lastBeat.toString());
            flags.insert(new RiskFlagDao.NewFlag(flagId, attempt.attemptId(), attempt.examId(), code.name(),
                    code.severity().name(), code.weight(), FlagRaised.SOURCE_SERVER, null, null, null, now, silenceMs, 1,
                    json.writeValueAsString(details)));
            FlagRaised event = new FlagRaised(attempt.attemptId(), attempt.examId(), attempt.userId(), code.name(),
                    FlagRaised.SOURCE_SERVER, now, null, silenceMs, 1, details, flagId);
            outbox.append(Topics.TELEMETRY_FLAGGED, attempt.attemptId().toString(), "RiskFlag",
                    new EventEnvelope<>(ids.next(), FlagRaised.TYPE, 1, now, attempt.attemptId(), null, event));
            risk.recompute(attempt.attemptId(), attempt.examId(), now);
            return true;
        }));
    }
}
