package com.examplatform.delivery.application;

import com.examplatform.assessment.api.PaperFacade;
import com.examplatform.assessment.api.PaperNotPublishableException;
import com.examplatform.assessment.api.PaperSummary;
import com.examplatform.assessment.api.PaperValidation;
import com.examplatform.delivery.domain.exam.Accommodation;
import com.examplatform.delivery.domain.exam.CapabilitySet;
import com.examplatform.delivery.domain.exam.Exam;
import com.examplatform.delivery.domain.exam.ExamRuleViolation;
import com.examplatform.delivery.domain.exam.ExamSettings;
import com.examplatform.delivery.domain.exam.ExamStatus;
import com.examplatform.delivery.domain.exam.ExamWindow;
import com.examplatform.delivery.domain.exam.LiveCoveragePolicy;
import com.examplatform.delivery.domain.exam.ProctoringCapability;
import com.examplatform.delivery.domain.exam.ProctoringPreset;
import com.examplatform.delivery.persistence.AttemptSnapshotDao;
import com.examplatform.delivery.persistence.ExamRepository;
import com.examplatform.delivery.persistence.ExamRosterDao;
import com.examplatform.identity.api.CohortFacade;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.identity.api.UserSummary;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.web.ApiException;
import com.examplatform.shared.web.ErrorCodes;
import com.examplatform.shared.web.RequestOrigin;
import com.examplatform.shared.web.ValidationFailedException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Exam configuration and lifecycle commands (PRD EXM-1..5, EXM-7, ACC-1/4; ARCHITECTURE §6.2). Examiners act only
 * on exams they own (creator or co-owner); others see 404. ADMIN may set accommodations and proctors (PRD §2).
 */
@Service
public class ExamService {

    private final ExamRepository exams;
    private final ExamRosterDao roster;
    private final AttemptSnapshotDao attempts;
    private final EligibilityService eligibility;
    private final PaperFacade papers;
    private final CohortFacade cohorts;
    private final IdentityFacade identity;
    private final AccessCodes accessCodes;
    private final DeliveryEvents events;
    private final DeliveryConfig config;
    private final AccommodationSync accommodationSync;
    private final UuidV7 ids;
    private final Clock clock;

    ExamService(ExamRepository exams, ExamRosterDao roster, AttemptSnapshotDao attempts, EligibilityService eligibility,
                PaperFacade papers, CohortFacade cohorts, IdentityFacade identity, AccessCodes accessCodes,
                DeliveryEvents events, DeliveryConfig config, AccommodationSync accommodationSync, UuidV7 ids,
                Clock clock) {
        this.exams = exams;
        this.roster = roster;
        this.attempts = attempts;
        this.eligibility = eligibility;
        this.papers = papers;
        this.cohorts = cohorts;
        this.identity = identity;
        this.accessCodes = accessCodes;
        this.events = events;
        this.config = config;
        this.accommodationSync = accommodationSync;
        this.ids = ids;
        this.clock = clock;
    }

    // ---- configuration -----------------------------------------------------------------------------------

    @Transactional
    public ExamViews.ExamView create(CurrentUser actor, ExamInput input, RequestOrigin origin) {
        ExamSettings settings = settings(input, null);
        requireUsablePaper(settings.paperId(), Set.of(actor.userId()));
        Set<UUID> cohortIds = requireCohorts(input.cohortIds());
        Set<UUID> candidateIds = requireStudents(input.candidateIds());
        Exam exam = Exam.draft(ids.next(), actor.userId(), settings, clock.instant());
        if (input.accessCode() != null && !input.accessCode().isBlank()) {
            exam.changeAccessCode(accessCodes.hash(input.accessCode()));
        }
        exams.saveAndFlush(exam); // the roster tables below are written with JdbcClient and reference this row
        roster.addOwner(exam.id(), actor.userId());
        roster.replaceCohorts(exam.id(), cohortIds);
        roster.replaceIndividuals(exam.id(), candidateIds);
        events.audit(actor, DeliveryEvents.EXAM_CREATED, exam, origin, Map.of());
        return view(exam);
    }

    /** DRAFT exams only (ARCHITECTURE §6.2). */
    @Transactional
    public ExamViews.ExamView update(CurrentUser actor, UUID examId, ExamInput input, RequestOrigin origin) {
        Exam exam = requireOwned(examId, actor);
        if (exam.status() != ExamStatus.DRAFT) {
            throw conflict("Only DRAFT exams can be edited", exam);
        }
        ExamSettings settings = settings(input, exam.settings());
        requireUsablePaper(settings.paperId(), Set.copyOf(roster.owners(examId)));
        Set<UUID> cohortIds = requireCohorts(input.cohortIds());
        Set<UUID> candidateIds = requireStudents(input.candidateIds());
        exam.reconfigure(settings);
        if (input.accessCode() != null) {
            exam.changeAccessCode(input.accessCode().isBlank() ? null : accessCodes.hash(input.accessCode()));
        }
        roster.replaceCohorts(examId, cohortIds);
        roster.replaceIndividuals(examId, candidateIds);
        events.audit(actor, DeliveryEvents.EXAM_UPDATED, exam, origin, Map.of());
        return view(exam);
    }

    @Transactional(readOnly = true)
    public ExamViews.ExamView get(CurrentUser actor, UUID examId) {
        return view(requireAccess(examId, actor));
    }

    @Transactional(readOnly = true)
    public List<ExamViews.ExamView> listOwned(CurrentUser actor) {
        return exams.findAllById(roster.examsOwnedBy(actor.userId())).stream()
                .sorted(Comparator.comparing(Exam::createdAt).reversed())
                .map(this::view)
                .toList();
    }

    /** Co-owners share "own exams" rights (PRD §2); the creator always stays an owner. */
    @Transactional
    public List<UUID> replaceCoOwners(CurrentUser actor, UUID examId, Set<UUID> coOwners, RequestOrigin origin) {
        Exam exam = requireOwned(examId, actor);
        Set<UUID> others = new LinkedHashSet<>(coOwners);
        others.remove(exam.ownerId());
        List<UUID> notExaminers = identity.summaries(others).stream()
                .filter(u -> u.role() != Role.EXAMINER || !u.active()).map(UserSummary::id).toList();
        if (!notExaminers.isEmpty() || identity.summaries(others).size() != others.size()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Co-owners must be active EXAMINER accounts");
        }
        roster.replaceCoOwners(examId, exam.ownerId(), others);
        events.audit(actor, DeliveryEvents.EXAM_OWNERS_CHANGED, exam, origin, Map.of("coOwners", others.size()));
        return roster.owners(examId);
    }

    // ---- lifecycle ---------------------------------------------------------------------------------------

    /**
     * PRD EXM-4: validates the paper and freezes it, materializes candidates with attempts, and schedules the exam,
     * all in one transaction, so a failure leaves nothing half-published.
     */
    @Transactional
    public ExamViews.ExamView publish(CurrentUser actor, UUID examId, RequestOrigin origin) {
        Exam exam = requireOwned(examId, actor);
        Instant now = clock.instant();
        List<String> problems = exam.settings().violations(config.enabledCapabilities());
        if (!problems.isEmpty()) {
            throw invalid("Exam configuration is invalid", problems);
        }
        requireUsablePaper(exam.paperId(), Set.copyOf(roster.owners(examId)));
        transition(exam, () -> exam.publish(now));
        PaperValidation validation = papers.validateForPublish(exam.paperId());
        if (!validation.valid()) {
            throw paperNotPublishable(validation);
        }
        try {
            papers.freeze(exam.paperId());
        } catch (PaperNotPublishableException e) {
            throw paperNotPublishable(e.validation());
        }
        int candidates = eligibility.materialize(exam, now);
        if (candidates == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, ErrorCodes.EXAM_HAS_NO_CANDIDATES,
                    "An exam needs at least one candidate (cohort member or individual)");
        }
        if (exam.capabilities().has(ProctoringCapability.LIVE_PROCTORING) && roster.proctorAssignments(examId).isEmpty()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "LIVE_PROCTORING needs at least one proctor");
        }
        events.audit(actor, DeliveryEvents.EXAM_PUBLISHED, exam, origin, Map.of("candidates", candidates));
        return view(exam);
    }

    /** PRD EXM-4: SCHEDULED → DRAFT before snapshot generation; derived candidates and untouched attempts go. */
    @Transactional
    public ExamViews.ExamView unpublish(CurrentUser actor, UUID examId, RequestOrigin origin) {
        Exam exam = requireOwned(examId, actor);
        transition(exam, () -> exam.unpublish(clock.instant()));
        attempts.deleteUntouchedAttempts(examId);
        roster.removeCohortCandidates(examId);
        events.audit(actor, DeliveryEvents.EXAM_UNPUBLISHED, exam, origin, Map.of());
        return view(exam);
    }

    /** PRD EXM-5: candidates are notified via the CANCELLED lifecycle event; attempts stay NOT_STARTED. */
    @Transactional
    public ExamViews.ExamView cancel(CurrentUser actor, UUID examId, RequestOrigin origin) {
        Exam exam = requireOwned(examId, actor);
        transition(exam, () -> exam.cancel(clock.instant()));
        events.publishPending(exam);
        events.audit(actor, DeliveryEvents.EXAM_CANCELLED, exam, origin, Map.of());
        return view(exam);
    }

    // ---- candidates, accommodations, proctors ------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<ExamViews.CandidateView> candidates(CurrentUser actor, UUID examId) {
        requireAccess(examId, actor);
        List<ExamRosterDao.CandidateRow> rows = roster.candidates(examId);
        Map<UUID, UserSummary> users = identity.summaries(rows.stream().map(ExamRosterDao.CandidateRow::userId).toList())
                .stream().collect(Collectors.toMap(UserSummary::id, Function.identity()));
        return rows.stream().map(r -> {
            UserSummary user = users.get(r.userId());
            return new ExamViews.CandidateView(r.userId(), user == null ? null : user.fullName(),
                    user == null ? null : user.externalId(), r.source(), r.extraSeconds() / 60, r.extraSeconds(),
                    r.accessibilityMode(), r.notes(), r.attemptId(), r.attemptStatus());
        }).toList();
    }

    /**
     * PRD ACC-1/ACC-4: extra time in minutes or percent (at most +100 %), accessibility mode and notes. After the
     * candidate's attempt has started, only extra-time increases are accepted, and the running deadline is
     * recomputed in the same transaction (ACC-4, F24).
     */
    @Transactional
    public ExamViews.CandidateView setAccommodation(CurrentUser actor, UUID examId, UUID userId, Integer extraMinutes,
                                                    Integer extraPercent, boolean accessibilityMode, String notes,
                                                    RequestOrigin origin) {
        Exam exam = requireAccess(examId, actor);
        if (!exam.acceptsCandidates()) {
            throw conflict("Accommodations can be set once the exam is published and until it closes", exam);
        }
        ExamRosterDao.CandidateRow current = roster.candidate(examId, userId)
                .orElseThrow(() -> ApiException.notFound("Candidate not found in this exam"));
        if (extraMinutes != null && extraPercent != null) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Give extraMinutes or extraPercent, not both");
        }
        Duration duration = exam.window().duration();
        int extraSeconds = extraMinutes != null ? extraMinutes * 60
                : extraPercent != null ? Math.toIntExact(duration.toSeconds() * extraPercent / 100) : 0;
        Accommodation previous = new Accommodation(current.extraSeconds(), current.accessibilityMode(), current.notes());
        Accommodation next;
        try {
            next = new Accommodation(extraSeconds, accessibilityMode, notes);
            next.requireWithin(duration);
            next.requireAllowedChange(previous, attempts.attemptStarted(examId, userId));
        } catch (ExamRuleViolation e) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, e.getMessage());
        }
        roster.setAccommodation(examId, userId, next.extraSeconds(), next.accessibilityMode(), next.notes(),
                clock.instant());
        events.audit(actor, DeliveryEvents.ACCOMMODATION_CHANGED, exam, origin, Map.of(
                "candidateId", userId.toString(),
                "extraSecondsFrom", previous.extraSeconds(), "extraSecondsTo", next.extraSeconds(),
                "accessibilityMode", next.accessibilityMode()));
        accommodationSync.apply(actor, exam, userId, next.extraSeconds(), origin);
        return candidates(actor, examId).stream().filter(c -> c.userId().equals(userId)).findFirst().orElseThrow();
    }

    /** Proctor assignments (PRD §2): empty {@code candidateIds} assigns the whole exam. */
    @Transactional
    public List<ExamViews.ProctorAssignmentView> assignProctors(CurrentUser actor, UUID examId,
                                                                List<ExamViews.ProctorAssignmentView> assignments,
                                                                RequestOrigin origin) {
        Exam exam = requireAccess(examId, actor);
        if (exam.status() != ExamStatus.DRAFT && !exam.acceptsCandidates()) {
            throw conflict("Proctors can be assigned until the exam closes", exam);
        }
        Set<UUID> proctorIds = assignments.stream().map(ExamViews.ProctorAssignmentView::proctorId)
                .collect(Collectors.toSet());
        List<UserSummary> found = identity.summaries(proctorIds);
        if (found.size() != proctorIds.size() || found.stream().anyMatch(u -> u.role() != Role.PROCTOR || !u.active())) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Every assignee must be an active PROCTOR");
        }
        Set<UUID> knownCandidates = roster.candidateIds(examId);
        List<ExamRosterDao.ProctorAssignment> rows = new ArrayList<>();
        for (ExamViews.ProctorAssignmentView assignment : assignments) {
            if (assignment.candidateIds().isEmpty()) {
                rows.add(new ExamRosterDao.ProctorAssignment(assignment.proctorId(), null));
            }
            for (UUID candidate : assignment.candidateIds()) {
                if (exam.status() != ExamStatus.DRAFT && !knownCandidates.contains(candidate)) {
                    throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Candidate " + candidate + " is not in this exam");
                }
                rows.add(new ExamRosterDao.ProctorAssignment(assignment.proctorId(), candidate));
            }
        }
        requireLiveCoverage(exam, rows, knownCandidates.size());
        roster.replaceProctorAssignments(examId, rows);
        events.audit(actor, DeliveryEvents.PROCTORS_ASSIGNED, exam, origin, Map.of("proctors", proctorIds.size()));
        return proctors(examId);
    }

    @Transactional(readOnly = true)
    public List<ExamViews.ProctorAssignmentView> proctors(CurrentUser actor, UUID examId) {
        requireAccess(examId, actor);
        return proctors(examId);
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private List<ExamViews.ProctorAssignmentView> proctors(UUID examId) {
        Map<UUID, List<UUID>> byProctor = new LinkedHashMap<>();
        for (ExamRosterDao.ProctorAssignment row : roster.proctorAssignments(examId)) {
            List<UUID> list = byProctor.computeIfAbsent(row.proctorId(), k -> new ArrayList<>());
            if (row.candidateId() != null) {
                list.add(row.candidateId());
            }
        }
        Map<UUID, String> names = byProctor.isEmpty() ? Map.of() : identity.summaries(byProctor.keySet()).stream()
                .collect(Collectors.toMap(UserSummary::id, UserSummary::fullName));
        return byProctor.entrySet().stream()
                .map(e -> new ExamViews.ProctorAssignmentView(e.getKey(), e.getValue(), names.get(e.getKey()))).toList();
    }

    /** Owners only; 404 for everyone else so exam IDs cannot be probed. */
    Exam requireOwned(UUID examId, CurrentUser actor) {
        Exam exam = exams.findById(examId).orElseThrow(() -> ApiException.notFound("Exam not found"));
        if (!roster.isOwner(examId, actor.userId())) {
            throw ApiException.notFound("Exam not found");
        }
        return exam;
    }

    /**
     * PRD LIV-2: on a live-proctored exam nobody is assigned more than the hard cap (whole-exam rows cover everyone).
     * Checked whenever assignments change; candidates materialize at publish, so the examiner splits them afterwards.
     */
    private static void requireLiveCoverage(Exam exam, List<ExamRosterDao.ProctorAssignment> rows, int candidateCount) {
        if (!exam.capabilities().has(ProctoringCapability.LIVE_PROCTORING)) {
            return;
        }
        Map<UUID, Integer> over = LiveCoveragePolicy.overHardCap(rows.stream()
                .map(r -> new LiveCoveragePolicy.Assignment(r.proctorId(), r.candidateId())).toList(), candidateCount);
        if (!over.isEmpty()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "A proctor can watch at most "
                    + LiveCoveragePolicy.HARD_CAP + " candidates live; " + over.size()
                    + " proctor(s) would watch more. Split the candidates between proctors.");
        }
    }

    /** Owners, or ADMIN (PRD §2: accommodations and proctor assignment). */
    Exam requireAccess(UUID examId, CurrentUser actor) {
        if (actor.role() == Role.ADMIN) {
            return exams.findById(examId).orElseThrow(() -> ApiException.notFound("Exam not found"));
        }
        return requireOwned(examId, actor);
    }

    private ExamSettings settings(ExamInput in, ExamSettings current) {
        CapabilitySet capabilities = in.capabilities() != null
                ? CapabilitySet.of(in.capabilities())
                : (in.preset() != null ? in.preset() : ProctoringPreset.NONE).capabilities();
        Integer duration = in.durationMinutes();
        ExamWindow window = new ExamWindow(in.entryOpensAt(), in.entryClosesAt(), in.hardCloseAt(),
                duration == null ? 0 : duration * 60);
        ExamSettings settings = new ExamSettings(in.title(), in.instructions(), in.paperId(), window, capabilities,
                Boolean.TRUE.equals(in.spotlightEnabled()),
                orDefault(in.spotlightRadiusPx(), current == null ? ExamSettings.DEFAULT_SPOTLIGHT_RADIUS : current.spotlightRadiusPx()),
                in.resultReleaseMode(), in.resultVisibility(), Boolean.TRUE.equals(in.floorTotalAtZero()),
                orDefault(in.snapshotLeadMinutes(), ExamSettings.DEFAULT_SNAPSHOT_LEAD),
                orDefault(in.maxPauseMinutes(), ExamSettings.DEFAULT_MAX_PAUSE),
                orDefault(in.evidenceRetentionDays(), ExamSettings.DEFAULT_RETENTION_DAYS));
        List<String> problems = settings.violations(config.enabledCapabilities());
        if (!problems.isEmpty()) {
            throw invalid("Exam configuration is invalid", problems);
        }
        return settings;
    }

    /** The paper must exist and belong to one of the exam's owners. */
    private void requireUsablePaper(UUID paperId, Set<UUID> owners) {
        PaperSummary paper = papers.summary(paperId)
                .filter(p -> owners.contains(p.ownerId()))
                .orElseThrow(() -> ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                        "Paper not found among the exam owners' papers"));
        if (paper.itemCount() == 0) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "The paper has no questions");
        }
    }

    private Set<UUID> requireCohorts(List<UUID> cohortIds) {
        Set<UUID> requested = Set.copyOf(cohortIds);
        Set<UUID> existing = cohorts.existing(requested);
        if (!existing.containsAll(requested)) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Unknown cohort IDs");
        }
        return requested;
    }

    private Set<UUID> requireStudents(List<UUID> userIds) {
        Set<UUID> requested = Set.copyOf(userIds);
        List<UserSummary> found = identity.summaries(requested);
        if (found.size() != requested.size() || found.stream().anyMatch(u -> u.role() != Role.STUDENT || !u.active())) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Individual candidates must be active STUDENT accounts");
        }
        return requested;
    }

    private static void transition(Exam exam, Runnable action) {
        try {
            action.run();
        } catch (ExamRuleViolation e) {
            throw ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, e.getMessage(), exam.status().name());
        }
    }

    private static ApiException conflict(String message, Exam exam) {
        return ApiException.conflict(ErrorCodes.INVALID_STATE_TRANSITION, message, exam.status().name());
    }

    private static ValidationFailedException invalid(String detail, List<String> problems) {
        return new ValidationFailedException(detail, problems.stream()
                .map(p -> new ValidationFailedException.FieldError("exam", p)).toList());
    }

    private static ApiException paperNotPublishable(PaperValidation validation) {
        return new ValidationFailedException(HttpStatus.UNPROCESSABLE_CONTENT, ErrorCodes.PAPER_NOT_PUBLISHABLE,
                "The paper cannot be published", validation.problems().stream()
                .map(p -> new ValidationFailedException.FieldError(
                        p.sectionOrdinal() == null ? "paper" : "paper.sections[" + (p.sectionOrdinal() - 1) + "]"
                                + (p.itemOrdinal() == null ? "" : ".items[" + (p.itemOrdinal() - 1) + "]"),
                        p.message()))
                .toList());
    }

    private static int orDefault(Integer value, int fallback) {
        return value == null ? fallback : value;
    }

    ExamViews.ExamView view(Exam exam) {
        ExamSettings s = exam.settings();
        return new ExamViews.ExamView(exam.id(), s.title(), s.instructions(), s.paperId(), exam.status(),
                s.window().entryOpensAt(), s.window().entryClosesAt(), s.window().hardCloseAt(),
                s.window().durationSeconds() / 60, exam.hasAccessCode(), s.capabilities().values(),
                s.spotlightEnabled(), s.spotlightRadiusPx(), s.releaseMode(), s.visibility(), s.floorTotalAtZero(),
                s.snapshotLeadMinutes(), s.maxPauseMinutes(), s.evidenceRetentionDays(),
                List.copyOf(roster.cohorts(exam.id())), List.copyOf(roster.individuals(exam.id())),
                roster.owners(exam.id()), exam.snapshotJobStatus(), exam.publishedAt(), exam.createdAt());
    }

}
