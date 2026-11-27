package com.examplatform.proctoring.application;

import com.examplatform.proctoring.domain.FlagCode;
import com.examplatform.proctoring.domain.RiskScorer;
import com.examplatform.proctoring.persistence.RiskFlagDao;
import com.examplatform.shared.events.EventEnvelope;
import com.examplatform.shared.events.proctoring.FlagRaised;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.outbox.ProcessedEventGuard;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code proctoring-review-indexer} (ARCHITECTURE §2.5): stores server-sourced flags from other modules (DEVICE_CHANGE,
 * LATE_SYNC_REJECTED, ACCOUNT_DEACTIVATED; those arrive without a {@code flagId}) and recomputes the attempt's risk and
 * review case for every flag, then updates the live tiles (LIV-2).
 */
@Service
public class FlagIndexer {

    static final String GROUP = "proctoring-review-indexer";
    private static final Logger log = LoggerFactory.getLogger(FlagIndexer.class);

    private final ProcessedEventGuard guard;
    private final RiskFlagDao flags;
    private final RiskService risk;
    private final UuidV7 ids;
    private final JsonMapper json;
    private final Clock clock;
    private final LiveService live;

    FlagIndexer(ProcessedEventGuard guard, RiskFlagDao flags, RiskService risk, UuidV7 ids, JsonMapper json,
                Clock clock, LiveService live) {
        this.live = live;
        this.guard = guard;
        this.flags = flags;
        this.risk = risk;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public void index(EventEnvelope<FlagRaised> envelope) {
        if (!guard.firstTime(GROUP, envelope.eventId())) {
            return;
        }
        FlagRaised flag = envelope.payload();
        if (flag.flagId() == null) {
            FlagCode code;
            try {
                code = FlagCode.valueOf(flag.code());
            } catch (IllegalArgumentException e) {
                log.warn("Dropping flag with unknown code {} for attempt {}", flag.code(), flag.attemptId());
                return;
            }
            flags.insert(new RiskFlagDao.NewFlag(ids.next(), flag.attemptId(), flag.examId(), code.name(),
                    code.severity().name(), code.weight(), flag.source(), null, null, flag.clientTime(),
                    flag.serverTime(), flag.durationMs(), flag.count(), json.writeValueAsString(flag.details())));
        }
        RiskScorer.Assessment assessment = risk.recompute(flag.attemptId(), flag.examId(), clock.instant());
        live.riskChanged(flag.examId(), flag.attemptId(), assessment.band().name(), flag.code(), flag.serverTime());
    }
}
