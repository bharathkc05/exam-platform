package com.examplatform.delivery.application;

import com.examplatform.delivery.application.AttemptViews.CheckStep;
import com.examplatform.delivery.application.AttemptViews.StepOutcome;
import com.examplatform.delivery.domain.attempt.AttemptState;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.attempt.HonestyDeclaration;
import com.examplatform.delivery.domain.exam.CapabilitySet;
import com.examplatform.delivery.domain.exam.ConsentNotice;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.domain.exam.ProctoringCapability;
import com.examplatform.delivery.persistence.AttemptRuntimeDao;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.identity.api.UserSummary;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.ratelimit.RateLimitPolicy;
import com.examplatform.shared.ratelimit.RateLimiter;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.storage.ObjectStorage;
import com.examplatform.shared.storage.PresignedPost;
import com.examplatform.shared.storage.StoredObject;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * The mandatory pre-exam System Check (PRD §5.6, SYS-1, PRV-1; ARCHITECTURE §4.1). Runnable from
 * {@code entryOpensAt − 60 min} until {@code entryClosesAt}, without limit. The server re-validates every measured
 * value against the thresholds instead of trusting the client's verdict, stores each run, and moves the attempt to
 * READY for 60 minutes when all required steps pass.
 */
@Service
public class SystemCheckService {

    static final Duration CHECK_LEAD = Duration.ofMinutes(60);
    static final Duration CHECK_VALIDITY = Duration.ofMinutes(60);
    static final Duration UPLOAD_TTL = Duration.ofSeconds(60);
    static final long MAX_BASELINE_BYTES = 512_000;
    static final int MAX_RTT_MS = 500;
    static final int MIN_DOWNLINK_KBPS = 1_000;
    static final int MIN_DOWNLINK_LIVE_KBPS = 2_000;
    static final int MIN_VIDEO_WIDTH = 640;
    static final int MIN_VIDEO_HEIGHT = 480;

    private static final Pattern EDGE = Pattern.compile("Edg/(\\d+)");
    private static final Pattern CHROME = Pattern.compile("Chrome/(\\d+)");
    private static final Pattern MOBILE = Pattern.compile("Mobile|Android|iPhone|iPad");
    private static final Pattern OTHER_CHROMIUM = Pattern.compile("OPR/|SamsungBrowser|YaBrowser|Vivaldi");
    private static final Logger log = LoggerFactory.getLogger(SystemCheckService.class);

    /**
     * What the browser measured (PRD §5.6). {@code clientSteps} is the client's own verdict per step, e.g. that the
     * required APIs exist; the server additionally checks the numbers.
     */
    public record Submission(Map<CheckStep, Boolean> clientSteps, Integer bandwidthKbps, Integer rttMs,
                             Integer clockOffsetMs, Boolean extendedDisplay, Integer videoWidth, Integer videoHeight,
                             String displaySurface, Boolean fullscreen, String baselineKey,
                             Map<String, Double> baselinePose, String os) {
        public Submission {
            clientSteps = clientSteps == null ? Map.of() : Map.copyOf(clientSteps);
            baselinePose = baselinePose == null ? null : Map.copyOf(baselinePose);
        }
    }

    private final AttemptCommands commands;
    private final ExamRepository exams;
    private final AttemptRuntimeDao dao;
    private final AttemptEvents events;
    private final SnapshotService snapshots;
    private final SnapshotStore store;
    private final IdentityFacade identity;
    private final ObjectStorage storage;
    private final RateLimiter rateLimiter;
    private final AttemptRuntimeConfig config;
    private final UuidV7 ids;
    private final JsonMapper json;
    private final Clock clock;

    SystemCheckService(AttemptCommands commands, ExamRepository exams, AttemptRuntimeDao dao, AttemptEvents events,
                       SnapshotService snapshots, SnapshotStore store, IdentityFacade identity, ObjectStorage storage,
                       RateLimiter rateLimiter, AttemptRuntimeConfig config, UuidV7 ids, JsonMapper json, Clock clock) {
        this.commands = commands;
        this.exams = exams;
        this.dao = dao;
        this.events = events;
        this.snapshots = snapshots;
        this.store = store;
        this.identity = identity;
        this.storage = storage;
        this.rateLimiter = rateLimiter;
        this.config = config;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
    }

    /** {@code GET /system-check/config}: required steps, thresholds and the consent notice. */
    public AttemptViews.SystemCheckConfig config(CurrentUser user, UUID attemptId) {
        AttemptViews.SystemCheckConfig base = commands.run(user, attemptId, "SYSTEM_CHECK_CONFIG", RequestOrigin.system(), () -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            Exam exam = exam(attempt);
            AttemptViews.ConsentNoticeView consent = exam.consentVersion().map(version -> {
                ConsentNotice.Rendered notice = notice(exam, version);
                String latest = dao.latestConsent(attemptId).filter(c -> c.version().equals(version))
                        .map(AttemptRuntimeDao.ConsentRow::decision).orElse(null);
                return new AttemptViews.ConsentNoticeView(version, notice.text(), notice.sha256(), latest);
            }).orElse(null);
            return new AttemptViews.SystemCheckConfig(attemptId, exam.title(), attempt.state(), clock.instant(),
                    checkOpensAt(exam), exam.window().entryClosesAt(), attempt.checkValidUntil(),
                    requiredSteps(exam.capabilities()), thresholds(exam.capabilities()), consent, ownerContact(exam),
                    new AttemptViews.DeclarationView(HonestyDeclaration.CURRENT_VERSION, HonestyDeclaration.TEXT),
                    exam.settings().instructions(), List.of());
        });
        return base.withSections(sections(user, attemptId, base.state()));
    }

    /**
     * PRD SYS-5: the candidate's own sections and question counts (pools already expanded), from their snapshot. A
     * candidate who opens the pre-test pages before the job reached them gets their snapshot now (F22), as the
     * System Check would; if that is not possible yet the list stays empty.
     */
    private List<AttemptViews.FormatSection> sections(CurrentUser user, UUID attemptId, AttemptState state) {
        if (state == AttemptState.NOT_STARTED || state == AttemptState.READY) {
            ensureSnapshot(user, attemptId);
        }
        return store.snapshot(attemptId)
                .map(snapshot -> snapshot.sections().stream()
                        .map(s -> new AttemptViews.FormatSection(s.ordinal(), s.title(), s.items().size()))
                        .toList())
                .orElse(List.of());
    }

    /** PRD §5.6 step 7, PRV-1: records the decision with the hash of the exact text shown. */
    public AttemptViews.ConsentRecorded consent(CurrentUser user, UUID attemptId, String version, boolean accepted,
                                                RequestOrigin origin) {
        return commands.run(user, attemptId, "CONSENT", origin, () -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            Exam exam = exam(attempt);
            requireCheckable(attempt, exam);
            String pinned = exam.consentVersion().orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST,
                    ErrorCodes.VALIDATION_FAILED, "This exam does not require consent"));
            if (!pinned.equals(version)) {
                throw ApiException.conflict(ErrorCodes.CONSENT_VERSION_MISMATCH,
                        "The notice has changed; reload it before deciding", attempt.state().name());
            }
            ConsentNotice.Rendered notice = notice(exam, pinned);
            String decision = accepted ? "ACCEPTED" : "DECLINED";
            dao.insertConsent(ids.next(), attemptId, user.userId(), pinned, notice.sha256(), decision, origin.ip(),
                    clock.instant());
            events.audit(user, AttemptEvents.CONSENT_RECORDED, attempt, origin, null,
                    Map.of("version", pinned, "decision", decision));
            return new AttemptViews.ConsentRecorded(pinned, decision, ownerContact(exam));
        });
    }

    /**
     * PRD SYS-4: records the honesty declaration in the audit trail with the version and the hash of the exact text.
     * Repeating it (a reload of the details step) records it again; it never changes the attempt's state.
     */
    public AttemptViews.DeclarationRecorded declare(CurrentUser user, UUID attemptId, String version,
                                                    RequestOrigin origin) {
        return commands.run(user, attemptId, "DECLARATION", origin, () -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            requireCheckable(attempt, exam(attempt));
            if (!HonestyDeclaration.CURRENT_VERSION.equals(version)) {
                throw ApiException.conflict(ErrorCodes.DECLARATION_VERSION_MISMATCH,
                        "The declaration has changed; reload it before agreeing", attempt.state().name());
            }
            String sha256 = HonestyDeclaration.sha256();
            events.audit(user, AttemptEvents.HONESTY_DECLARED, attempt, origin, null,
                    Map.of("version", version, "textSha256", sha256));
            return new AttemptViews.DeclarationRecorded(version, sha256);
        });
    }

    /** PRD §5.6 step 8, AD-13: a 60 s single-key POST policy for the baseline image, after consent. */
    public AttemptViews.BaselineUpload presignBaseline(CurrentUser user, UUID attemptId, RequestOrigin origin) {
        rateLimiter.check(RateLimitPolicy.PRESIGN, attemptId.toString());
        return commands.run(user, attemptId, "BASELINE_PRESIGN", origin, () -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            Exam exam = exam(attempt);
            requireCheckable(attempt, exam);
            if (!exam.capabilities().has(ProctoringCapability.WEBCAM_REQUIRED)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED,
                        "This exam does not use the webcam");
            }
            if (!consentAccepted(attemptId, exam)) {
                throw ApiException.conflict(ErrorCodes.CONSENT_REQUIRED, "Accept the privacy notice first",
                        attempt.state().name());
            }
            String key = baselinePrefix(attempt) + ids.next() + ".jpg";
            PresignedPost post = storage.presignPost(storage.properties().evidenceBucket(), key, "image/jpeg",
                    MAX_BASELINE_BYTES, UPLOAD_TTL);
            return new AttemptViews.BaselineUpload(post.url(), post.objectKey(), post.formFields(), post.expiresAt());
        });
    }

    /** {@code POST /system-check}: stores the run; NOT_STARTED/READY → READY when every required step passes. */
    public AttemptViews.SystemCheckResult submit(CurrentUser user, UUID attemptId, Submission submission,
                                                 RequestOrigin origin) {
        AttemptViews.SystemCheckResult result = commands.run(user, attemptId, "PASS_CHECK", origin, () -> {
            ExamAttempt attempt = commands.owned(attemptId, user);
            Exam exam = exam(attempt);
            requireCheckable(attempt, exam);
            Instant now = clock.instant();
            Map<CheckStep, StepOutcome> outcomes = evaluate(attempt, exam, submission, origin);
            boolean passed = outcomes.values().stream().allMatch(StepOutcome::passed);
            dao.insertSystemCheck(ids.next(), attemptId, passed, json.writeValueAsString(outcomes),
                    browser(origin.userAgent()).map(Browser::label).orElse(null), truncate(submission.os(), 64),
                    submission.bandwidthKbps(), submission.rttMs(), submission.clockOffsetMs(),
                    outcomes.containsKey(CheckStep.BASELINE) ? submission.baselineKey() : null,
                    submission.baselinePose() == null ? null : json.writeValueAsString(submission.baselinePose()),
                    now);
            if (passed) {
                attempt.markReady(now.plus(CHECK_VALIDITY));
                events.audit(user, AttemptEvents.SYSTEM_CHECK_PASSED, attempt, origin, null,
                        Map.of("checkValidUntil", attempt.checkValidUntil().toString()));
            }
            return new AttemptViews.SystemCheckResult(passed, outcomes, attempt.state(), attempt.checkValidUntil());
        });
        if (result.passed()) {
            ensureSnapshot(user, attemptId);
        }
        return result;
    }

    // ---- evaluation --------------------------------------------------------------------------------------

    private Map<CheckStep, StepOutcome> evaluate(ExamAttempt attempt, Exam exam, Submission s, RequestOrigin origin) {
        CapabilitySet caps = exam.capabilities();
        Thresholds limits = Thresholds.of(caps, config.minBrowserMajor());
        Map<CheckStep, StepOutcome> outcomes = new EnumMap<>(CheckStep.class);
        for (CheckStep step : requiredSteps(caps)) {
            boolean client = Boolean.TRUE.equals(s.clientSteps().get(step));
            StepOutcome outcome = switch (step) {
                case BROWSER -> browserOutcome(origin.userAgent(), client);
                case NETWORK -> s.rttMs() == null || s.bandwidthKbps() == null ? fail("Network was not measured")
                        : s.rttMs() >= limits.maxRttMs() ? fail("Round-trip time " + s.rttMs() + " ms is too high")
                        : s.bandwidthKbps() < limits.minDownlinkKbps() ? fail("Downlink " + s.bandwidthKbps() + " kbps is too low")
                        : client ? pass() : fail("The WebSocket test failed");
                case CLOCK -> pass(); // informational: the server clock is authoritative (PRD §5.6 step 3)
                case DISPLAYS -> !Boolean.FALSE.equals(s.extendedDisplay())
                        ? fail("Disconnect external or extended displays") : client ? pass() : fail("Display check failed");
                case WEBCAM -> s.videoWidth() == null || s.videoHeight() == null
                        || s.videoWidth() < MIN_VIDEO_WIDTH || s.videoHeight() < MIN_VIDEO_HEIGHT
                        ? fail("Camera resolution must be at least 640x480") : client ? pass() : fail("Camera check failed");
                case SCREEN_SHARE -> !"monitor".equals(s.displaySurface())
                        ? fail("Share your entire screen") : client ? pass() : fail("Screen share check failed");
                case CONSENT -> consentAccepted(attempt.id(), exam) ? pass() : fail("Consent is required");
                case BASELINE -> baselineOutcome(attempt, s.baselineKey(), client);
                case FULLSCREEN -> Boolean.TRUE.equals(s.fullscreen()) && client ? pass() : fail("Fullscreen was not entered");
            };
            outcomes.put(step, outcome);
        }
        return outcomes;
    }

    private StepOutcome browserOutcome(String userAgent, boolean client) {
        Optional<Browser> browser = browser(userAgent);
        if (browser.isEmpty()) {
            return fail("Install the latest Chrome or Edge on a laptop or desktop");
        }
        if (browser.get().major() < config.minBrowserMajor()) {
            return fail("Update " + browser.get().name() + " to version " + config.minBrowserMajor() + " or later");
        }
        return client ? pass() : fail("A required browser feature is missing");
    }

    private StepOutcome baselineOutcome(ExamAttempt attempt, String key, boolean client) {
        if (key == null || !key.startsWith(baselinePrefix(attempt)) || key.contains("..")) {
            return fail("No baseline photo was uploaded");
        }
        try {
            Optional<StoredObject> stored = storage.head(storage.properties().evidenceBucket(), key);
            if (stored.isEmpty()) {
                return fail("The baseline photo did not arrive; retake it");
            }
            if (stored.get().sizeBytes() > MAX_BASELINE_BYTES || !"image/jpeg".equals(stored.get().contentType())) {
                return fail("The baseline photo is not a valid JPEG");
            }
        } catch (RuntimeException e) {
            log.warn("Baseline HEAD failed for attempt {} ({})", attempt.id(), e.getClass().getSimpleName());
            return fail("Photo storage is unavailable; retry shortly");
        }
        return client ? pass() : fail("Face position or lighting check failed");
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    /** Steps that apply to the exam (PRD §5.6 table). */
    static List<CheckStep> requiredSteps(CapabilitySet caps) {
        List<CheckStep> steps = new ArrayList<>(List.of(CheckStep.BROWSER, CheckStep.NETWORK, CheckStep.CLOCK,
                CheckStep.DISPLAYS));
        if (caps.has(ProctoringCapability.WEBCAM_REQUIRED)) {
            steps.add(CheckStep.WEBCAM);
        }
        if (caps.has(ProctoringCapability.SCREEN_SHARE_REQUIRED)) {
            steps.add(CheckStep.SCREEN_SHARE);
        }
        if (caps.requiresConsent()) {
            steps.add(CheckStep.CONSENT);
        }
        if (caps.has(ProctoringCapability.WEBCAM_REQUIRED)) {
            steps.add(CheckStep.BASELINE);
        }
        if (caps.has(ProctoringCapability.LOCKDOWN)) {
            steps.add(CheckStep.FULLSCREEN);
        }
        return steps;
    }

    private AttemptViews.Thresholds thresholds(CapabilitySet caps) {
        Thresholds t = Thresholds.of(caps, config.minBrowserMajor());
        return new AttemptViews.Thresholds(t.maxRttMs(), t.minDownlinkKbps(), MIN_VIDEO_WIDTH, MIN_VIDEO_HEIGHT,
                t.minBrowserMajor());
    }

    private record Thresholds(int maxRttMs, int minDownlinkKbps, int minBrowserMajor) {
        static Thresholds of(CapabilitySet caps, int minBrowserMajor) {
            return new Thresholds(MAX_RTT_MS, caps.has(ProctoringCapability.LIVE_PROCTORING)
                    ? MIN_DOWNLINK_LIVE_KBPS : MIN_DOWNLINK_KBPS, minBrowserMajor);
        }
    }

    record Browser(String name, int major) {
        String label() {
            return name + " " + major;
        }
    }

    /** PRD NFR-9: desktop Chrome or Edge only, from the server-observed User-Agent. */
    static Optional<Browser> browser(String userAgent) {
        if (userAgent == null || MOBILE.matcher(userAgent).find() || OTHER_CHROMIUM.matcher(userAgent).find()) {
            return Optional.empty();
        }
        Matcher edge = EDGE.matcher(userAgent);
        if (edge.find()) {
            return Optional.of(new Browser("Edge", Integer.parseInt(edge.group(1))));
        }
        Matcher chrome = CHROME.matcher(userAgent);
        return chrome.find() ? Optional.of(new Browser("Chrome", Integer.parseInt(chrome.group(1)))) : Optional.empty();
    }

    /** Check window (PRD §5.6) and state: only NOT_STARTED/READY attempts of a live exam can be checked. */
    private void requireCheckable(ExamAttempt attempt, Exam exam) {
        if (attempt.state() != AttemptState.NOT_STARTED && attempt.state() != AttemptState.READY) {
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION,
                    "The system check is only for attempts that have not started", attempt.state().name());
        }
        Instant now = clock.instant();
        if (!exam.acceptsCandidates() || now.isBefore(checkOpensAt(exam)) || now.isAfter(exam.window().entryClosesAt())) {
            throw ApiException.conflict(ErrorCodes.CHECK_WINDOW_CLOSED,
                    "The system check opens 60 minutes before the exam and closes with the entry window",
                    attempt.state().name());
        }
    }

    boolean consentAccepted(UUID attemptId, Exam exam) {
        return exam.consentVersion().map(version -> dao.latestConsent(attemptId)
                        .filter(c -> c.version().equals(version) && "ACCEPTED".equals(c.decision())).isPresent())
                .orElse(true);
    }

    private ConsentNotice.Rendered notice(Exam exam, String version) {
        return ConsentNotice.render(version, exam.title(), exam.capabilities(), exam.evidenceRetentionDays(),
                config.grievanceContact());
    }

    /** PRD F26: shown when consent is declined. Names only; contact goes through the grievance channel. */
    private String ownerContact(Exam exam) {
        String owner = identity.summaries(List.of(exam.ownerId())).stream().findFirst().map(UserSummary::fullName)
                .orElse("the exam owner");
        return owner + " (exam owner), or " + config.grievanceContact();
    }

    private Exam exam(ExamAttempt attempt) {
        return exams.findById(attempt.examId()).orElseThrow(() -> ApiException.notFound("Exam not found"));
    }

    private static Instant checkOpensAt(Exam exam) {
        return exam.window().entryOpensAt().minus(CHECK_LEAD);
    }

    /** Baseline images live under the exam's evidence prefix so retention purges them too (PRD PRV-2). */
    static String baselinePrefix(ExamAttempt attempt) {
        return "evidence/" + attempt.examId() + "/" + attempt.id() + "/baseline-";
    }

    /** PRD F22: a candidate who reaches READY without a snapshot gets one now, not at the next job pass. */
    private void ensureSnapshot(CurrentUser user, UUID attemptId) {
        try {
            if (store.snapshot(attemptId).isEmpty()) {
                UUID examId = commands.owned(attemptId, user).examId();
                snapshots.generateForAttempt(examId, attemptId, user.userId(), clock.instant());
            }
        } catch (RuntimeException e) {
            log.warn("On-demand snapshot for attempt {} failed; the job retries", attemptId, e);
        }
    }

    private static StepOutcome pass() {
        return new StepOutcome(true, null);
    }

    private static StepOutcome fail(String reason) {
        return new StepOutcome(false, reason);
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
