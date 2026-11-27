package com.examplatform.proctoring.application;

import com.examplatform.delivery.api.AttemptContext;
import com.examplatform.delivery.api.AttemptQueryFacade;
import com.examplatform.delivery.api.ExamQueryFacade;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.identity.api.UserSummary;
import com.examplatform.proctoring.domain.LiveIdentity;
import com.examplatform.proctoring.domain.LivePresence;
import com.examplatform.proctoring.persistence.LiveDao;
import com.examplatform.shared.auditing.AuditTrail;
import com.examplatform.shared.events.audit.AuditEvent;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Live proctoring (PRD LIV-1, LIV-2, LIV-6, LIV-8): SFU join tokens, the proctor grid and SFU presence from LiveKit
 * webhooks. Streaming is best-effort and never changes an attempt (invariant 6); proctor actions are separate
 * commands in delivery.
 */
@Service
public class LiveService {

    static final String LIVE_MONITORING_STARTED = "LIVE_MONITORING_STARTED";
    static final String LIVE_CAPABILITY = "LIVE_PROCTORING";
    private static final Duration PRESENCE_RETENTION = Duration.ofDays(1);
    private static final int RECOMMENDED_PER_PROCTOR = 30;

    private final LiveKitProperties props;
    private final LiveKitTokens tokens;
    private final LivePresenceStore presence;
    private final LiveDeltas deltas;
    private final LiveDao dao;
    private final ExamQueryFacade exams;
    private final AttemptQueryFacade attempts;
    private final IdentityFacade identity;
    private final AuditTrail audit;
    private final Clock clock;

    LiveService(LiveKitProperties props, LiveKitTokens tokens, LivePresenceStore presence, LiveDeltas deltas,
                LiveDao dao, ExamQueryFacade exams, AttemptQueryFacade attempts, IdentityFacade identity,
                AuditTrail audit, Clock clock) {
        this.props = props;
        this.tokens = tokens;
        this.presence = presence;
        this.deltas = deltas;
        this.dao = dao;
        this.exams = exams;
        this.attempts = attempts;
        this.identity = identity;
        this.audit = audit;
        this.clock = clock;
    }

    /** Live-proctored exams the user may watch: assigned ones for a PROCTOR, all for ADMIN. */
    public List<LiveViews.LiveExam> exams(CurrentUser user) {
        return exams.liveExams(user.userId(), user.role() == Role.ADMIN).stream().map(LiveService::view).toList();
    }

    /** PRD LIV-1: publish-only token for the candidate's own running attempt. */
    public LiveViews.JoinToken candidateToken(CurrentUser user, UUID attemptId) {
        AttemptContext attempt = attempts.context(attemptId)
                .filter(a -> a.userId().equals(user.userId()))
                .orElseThrow(() -> ApiException.notFound("Attempt not found"));
        if (!attempt.capabilities().contains(LIVE_CAPABILITY)) {
            throw ApiException.notFound("This exam is not live-proctored");
        }
        if (!attempt.running()) {
            throw ApiException.conflict(ErrorCodes.ATTEMPT_NOT_IN_PROGRESS, "The attempt is not running", attempt.state());
        }
        requireConfigured();
        String room = LiveIdentity.room(attempt.examId());
        LiveIdentity.Candidate who = new LiveIdentity.Candidate(attemptId);
        LiveKitTokens.Issued issued = tokens.candidate(room, who);
        return new LiveViews.JoinToken(props.publicUrl(), issued.token(), room, who.value(), issued.expiresAt());
    }

    /** PRD LIV-2: hidden, subscribe-only token; starting to watch is audited. */
    @Transactional
    public LiveViews.JoinToken staffToken(CurrentUser user, UUID examId, RequestOrigin origin) {
        requireWatchable(user, examId);
        requireConfigured();
        String room = LiveIdentity.room(examId);
        LiveIdentity.Staff who = new LiveIdentity.Staff(user.userId());
        LiveKitTokens.Issued issued = tokens.staff(room, who);
        audit.record(new AuditEvent(user.userId(), user.role().name(), LIVE_MONITORING_STARTED, "Exam", examId, examId,
                null, origin.ip(), null, Map.of()));
        return new LiveViews.JoinToken(props.publicUrl(), issued.token(), room, who.value(), issued.expiresAt());
    }

    /** PRD LIV-2/LIV-8: the candidates this user watches, with state, risk, SFU presence and covering proctors. */
    @Transactional(readOnly = true)
    public LiveViews.Grid grid(CurrentUser user, UUID examId) {
        ExamQueryFacade.LiveExam exam = requireWatchable(user, examId);
        List<ExamQueryFacade.RosterEntry> roster = exams.roster(examId);
        List<ExamQueryFacade.ProctorCoverage> coverage = exams.proctorCoverage(examId);

        Set<UUID> wholeExam = new HashSet<>();
        Map<UUID, Set<UUID>> proctorsByCandidate = new HashMap<>();
        for (ExamQueryFacade.ProctorCoverage c : coverage) {
            if (c.candidateId() == null) {
                wholeExam.add(c.proctorId());
            } else {
                proctorsByCandidate.computeIfAbsent(c.candidateId(), k -> new LinkedHashSet<>()).add(c.proctorId());
            }
        }
        boolean seesAll = user.role() == Role.ADMIN || wholeExam.contains(user.userId());
        List<ExamQueryFacade.RosterEntry> visible = roster.stream()
                .filter(r -> seesAll || proctorsByCandidate.getOrDefault(r.candidateId(), Set.of()).contains(user.userId()))
                .toList();

        Set<UUID> proctorIds = coverage.stream().map(ExamQueryFacade.ProctorCoverage::proctorId).collect(Collectors.toSet());
        Set<UUID> people = new HashSet<>(proctorIds);
        visible.forEach(r -> people.add(r.candidateId()));
        Map<UUID, UserSummary> names = people.isEmpty() ? Map.of()
                : identity.summaries(people).stream().collect(Collectors.toMap(UserSummary::id, Function.identity()));
        Map<UUID, LiveDao.TileRisk> risks = dao.risks(examId).stream()
                .collect(Collectors.toMap(LiveDao.TileRisk::attemptId, Function.identity()));
        Optional<Map<String, LivePresence>> known = presence.all(examId);
        Map<String, LivePresence> sfu = known.orElse(Map.of());

        List<LiveViews.Tile> tiles = new ArrayList<>();
        for (ExamQueryFacade.RosterEntry r : visible) {
            UserSummary person = names.get(r.candidateId());
            LiveDao.TileRisk risk = r.attemptId() == null ? null : risks.get(r.attemptId());
            LivePresence p = r.attemptId() == null ? LivePresence.NONE
                    : sfu.getOrDefault(new LiveIdentity.Candidate(r.attemptId()).value(), LivePresence.NONE);
            List<UUID> covering = new ArrayList<>(wholeExam);
            proctorsByCandidate.getOrDefault(r.candidateId(), Set.of()).stream()
                    .filter(id -> !wholeExam.contains(id)).forEach(covering::add);
            tiles.add(new LiveViews.Tile(r.candidateId(), person == null ? null : person.fullName(),
                    person == null ? null : person.externalId(), r.attemptId(),
                    r.state() == null ? "NOT_STARTED" : r.state(),
                    risk == null ? "LOW" : risk.band(), risk == null ? null : risk.score(),
                    risk == null ? null : risk.lastFlagCode(), risk == null ? null : risk.lastFlagAt(),
                    known.isPresent() ? p.connected() : null, p.camera(), p.screen(), covering));
        }
        tiles.sort(Comparator.comparing((LiveViews.Tile t) -> t.name() == null ? "" : t.name(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(t -> t.candidateId().toString()));

        List<LiveViews.Staff> staff = proctorIds.stream()
                .map(id -> new LiveViews.Staff(id, Optional.ofNullable(names.get(id)).map(UserSummary::fullName).orElse(null),
                        sfu.getOrDefault(new LiveIdentity.Staff(id).value(), LivePresence.NONE).connected()))
                .sorted(Comparator.comparing(s -> s.name() == null ? "" : s.name(), String.CASE_INSENSITIVE_ORDER))
                .toList();
        return new LiveViews.Grid(examId, exam.title(), exam.status(), exam.effectiveCloseAt(), RECOMMENDED_PER_PROCTOR,
                tiles, staff);
    }

    /** A signature-verified LiveKit webhook: participant joins/leaves and camera/screen tracks (LIV-2, LIV-8). */
    public void onWebhook(LiveViews.WebhookEvent event) {
        if (event == null || event.room() == null || event.participant() == null) {
            return;
        }
        Optional<UUID> examId = LiveIdentity.examOf(event.room().name());
        Optional<LiveIdentity> who = LiveIdentity.parse(event.participant().identity());
        Optional<LivePresence.Change> change = change(event);
        if (examId.isEmpty() || who.isEmpty() || change.isEmpty()) {
            return;
        }
        Optional<ExamQueryFacade.LiveExam> exam = exams.liveExam(examId.get());
        if (exam.isEmpty()) {
            return;
        }
        Instant at = createdAt(event.createdAt());
        Instant expiresAt = exam.get().effectiveCloseAt().plus(PRESENCE_RETENTION);
        presence.apply(examId.get(), who.get(), change.get(), at, expiresAt).ifPresent(p -> deltas.push(examId.get(),
                switch (who.get()) {
                    case LiveIdentity.Candidate c -> LiveViews.TileDelta.presence(c.attemptId(), p.connected(), p.camera(), p.screen());
                    case LiveIdentity.Staff s -> new LiveViews.StaffDelta(s.userId(), p.connected());
                }));
    }

    /** Whether a webhook body carries LiveKit's valid signature. */
    public boolean webhookSigned(String authorization, byte[] body) {
        return tokens.webhookValid(authorization, body);
    }

    /** {@code proctoring-live}: attempt state on the tiles. */
    void attemptStateChanged(UUID examId, UUID attemptId, String state) {
        deltas.push(examId, LiveViews.TileDelta.state(attemptId, state));
    }

    /** PRD LIV-4: the proctors are alerted when a pause ran out and the attempt resumed by itself. */
    void autoResumed(UUID examId, UUID attemptId, Instant at) {
        deltas.toTopic(LiveDeltas.alerts(examId), new LiveViews.AlertPush("AUTO_RESUMED", attemptId, null, null, at));
    }

    /** {@code proctoring-review-indexer}: risk band and latest flag on the tiles. */
    void riskChanged(UUID examId, UUID attemptId, String band, String flagCode, Instant flagAt) {
        deltas.push(examId, LiveViews.TileDelta.risk(attemptId, band, flagCode, flagAt));
    }

    private ExamQueryFacade.LiveExam requireWatchable(CurrentUser user, UUID examId) {
        ExamQueryFacade.LiveExam exam = exams.liveExam(examId)
                .orElseThrow(() -> ApiException.notFound("No live-proctored exam is scheduled or open with this ID"));
        if (user.role() != Role.ADMIN && !exams.isAssignedProctor(examId, user.userId(), null)) {
            throw ApiException.notFound("No live-proctored exam is scheduled or open with this ID");
        }
        return exam;
    }

    private void requireConfigured() {
        if (!props.configured()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCodes.SERVICE_UNAVAILABLE,
                    "Live proctoring is not configured on this server");
        }
    }

    private static Optional<LivePresence.Change> change(LiveViews.WebhookEvent event) {
        String source = event.track() == null || event.track().source() == null ? "" : event.track().source();
        boolean camera = source.equals("CAMERA") || source.equals("1");
        boolean screen = source.equals("SCREEN_SHARE") || source.equals("3");
        return Optional.ofNullable(switch (event.event() == null ? "" : event.event()) {
            case "participant_joined" -> LivePresence.Change.JOINED;
            case "participant_left" -> LivePresence.Change.LEFT;
            case "track_published" -> camera ? LivePresence.Change.CAMERA_ON : screen ? LivePresence.Change.SCREEN_ON : null;
            case "track_unpublished" -> camera ? LivePresence.Change.CAMERA_OFF : screen ? LivePresence.Change.SCREEN_OFF : null;
            default -> null;
        });
    }

    private Instant createdAt(String seconds) {
        try {
            return seconds == null ? clock.instant() : Instant.ofEpochSecond(Long.parseLong(seconds));
        } catch (NumberFormatException e) {
            return clock.instant();
        }
    }

    private static LiveViews.LiveExam view(ExamQueryFacade.LiveExam e) {
        return new LiveViews.LiveExam(e.examId(), e.title(), e.status(), e.entryOpensAt(), e.effectiveCloseAt());
    }
}
