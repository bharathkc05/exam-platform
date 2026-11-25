package com.examplatform.delivery.domain.exam;

import com.examplatform.shared.events.exam.ExamLifecycleEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Exam aggregate (PRD EXM-1..5, §7.2; ARCHITECTURE §3.5). Owns scheduling, capabilities and release settings;
 * attempts are separate aggregates and are never mutated by exam transitions. Lifecycle events are collected and
 * drained into the outbox by the application service.
 */
@Entity
@Table(schema = "delivery", name = "exams")
public class Exam {

    public enum SnapshotJobStatus {
        NOT_STARTED,
        RUNNING,
        COMPLETED,
        PARTIAL_FAILURE
    }

    @Id
    private UUID id;

    @Column(name = "paper_id", nullable = false)
    private UUID paperId;

    @Column(nullable = false)
    private String title;

    private String instructions;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private UUID ownerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ExamStatus status;

    @Embedded
    private ExamWindow window;

    @Column(name = "access_code_hash")
    private String accessCodeHash;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    private String[] capabilities;

    @Column(name = "spotlight_enabled", nullable = false)
    private boolean spotlightEnabled;

    @Column(name = "spotlight_radius_px", nullable = false)
    private short spotlightRadiusPx;

    @Enumerated(EnumType.STRING)
    @Column(name = "result_release_mode", nullable = false)
    private ResultReleaseMode releaseMode;

    @Enumerated(EnumType.STRING)
    @Column(name = "result_visibility", nullable = false)
    private ResultVisibility visibility;

    @Column(name = "floor_total_at_zero", nullable = false)
    private boolean floorTotalAtZero;

    @Column(name = "snapshot_lead_minutes", nullable = false)
    private short snapshotLeadMinutes;

    @Column(name = "max_pause_minutes", nullable = false)
    private short maxPauseMinutes;

    @Column(name = "evidence_retention_days", nullable = false)
    private short evidenceRetentionDays;

    @Column(name = "consent_version")
    private String consentVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "snapshot_job_status", nullable = false)
    private SnapshotJobStatus snapshotJobStatus;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private Long version;

    @Transient
    private final List<ExamLifecycleEvent> pendingEvents = new ArrayList<>();

    protected Exam() {
    }

    private Exam(UUID id, UUID ownerId, Instant now) {
        this.id = Objects.requireNonNull(id, "id");
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId");
        this.status = ExamStatus.DRAFT;
        this.snapshotJobStatus = SnapshotJobStatus.NOT_STARTED;
        this.createdAt = now;
    }

    /** A new DRAFT exam; the settings must already be valid. */
    public static Exam draft(UUID id, UUID ownerId, ExamSettings settings, Instant now) {
        Exam exam = new Exam(id, ownerId, now);
        exam.apply(settings);
        return exam;
    }

    /** DRAFT only (ARCHITECTURE §6.2). */
    public void reconfigure(ExamSettings settings) {
        require(status == ExamStatus.DRAFT, "only DRAFT exams can be edited");
        apply(settings);
    }

    /** PRD EXM-7: set (hash) or clear the access code; allowed until the exam opens. */
    public void changeAccessCode(String newHash) {
        require(status == ExamStatus.DRAFT || status == ExamStatus.SCHEDULED,
                "the access code can only change before the exam opens");
        this.accessCodeHash = newHash;
    }

    /** PRD EXM-3/EXM-4: DRAFT → SCHEDULED; T0 must be in the future. Paper and candidates are checked by the caller. */
    public void publish(Instant now) {
        require(status == ExamStatus.DRAFT, "only DRAFT exams can be published");
        require(window.entryOpensAt().isAfter(now), "entryOpensAt must be in the future at publish");
        this.status = ExamStatus.SCHEDULED;
        this.publishedAt = now;
        this.snapshotJobStatus = SnapshotJobStatus.NOT_STARTED;
        // PRD PRV-1: the notice version is pinned at publish so later wording changes never alter it.
        this.consentVersion = capabilities().requiresConsent() ? ConsentNotice.CURRENT_VERSION : null;
    }

    /** PRD EXM-4: SCHEDULED → DRAFT, only before snapshot generation begins. */
    public void unpublish(Instant now) {
        require(status == ExamStatus.SCHEDULED, "only SCHEDULED exams can be unpublished");
        require(snapshotJobStatus == SnapshotJobStatus.NOT_STARTED && now.isBefore(snapshotsStartAt()),
                "snapshot generation has started; the exam can no longer be unpublished");
        this.status = ExamStatus.DRAFT;
        this.publishedAt = null;
    }

    /** PRD EXM-5, F23: only DRAFT or SCHEDULED exams can be cancelled. */
    public void cancel(Instant now) {
        require(status == ExamStatus.DRAFT || status == ExamStatus.SCHEDULED,
                "only DRAFT or SCHEDULED exams can be cancelled; terminate attempts individually instead");
        this.status = ExamStatus.CANCELLED;
        pendingEvents.add(new ExamLifecycleEvent(id, ExamLifecycleEvent.Kind.CANCELLED, now));
    }

    /** PRD §7.2: SCHEDULED → OPEN at entryOpensAt (system). */
    public void open(Instant now) {
        require(status == ExamStatus.SCHEDULED, "only SCHEDULED exams can open");
        require(!now.isBefore(window.entryOpensAt()), "the exam opens at entryOpensAt");
        this.status = ExamStatus.OPEN;
        pendingEvents.add(new ExamLifecycleEvent(id, ExamLifecycleEvent.Kind.OPENED, now));
    }

    /** PRD RES-5: OPEN → CLOSED once every attempt is terminal; the caller checks the attempts. */
    public void close(Instant now) {
        require(status == ExamStatus.OPEN, "only OPEN exams can close");
        require(!now.isBefore(window.hardCloseAt()), "the exam cannot close before hardCloseAt");
        this.status = ExamStatus.CLOSED;
        this.closedAt = now;
        pendingEvents.add(new ExamLifecycleEvent(id, ExamLifecycleEvent.Kind.CLOSED, now));
    }

    /** PRD RES-1, §7.2: CLOSED → RESULTS_RELEASED (manually, at hard close, or after review). */
    public void release(Instant now) {
        require(status == ExamStatus.CLOSED, "results can be released only once the exam is CLOSED");
        this.status = ExamStatus.RESULTS_RELEASED;
        this.releasedAt = now;
        pendingEvents.add(new ExamLifecycleEvent(id, ExamLifecycleEvent.Kind.RESULTS_RELEASED, now));
    }

    /** PRD §7.2: RESULTS_RELEASED → ARCHIVED, manually or 365 days after release. Archived exams are read-only. */
    public void archive(Instant now) {
        require(status == ExamStatus.RESULTS_RELEASED, "only exams with released results can be archived");
        this.status = ExamStatus.ARCHIVED;
        pendingEvents.add(new ExamLifecycleEvent(id, ExamLifecycleEvent.Kind.ARCHIVED, now));
    }

    public Instant releasedAt() {
        return releasedAt;
    }

    public ResultReleaseMode releaseMode() {
        return releaseMode;
    }

    public ResultVisibility visibility() {
        return visibility;
    }

    public boolean floorTotalAtZero() {
        return floorTotalAtZero;
    }

    /** Results are visible to candidates (RES-1, RES-2). */
    public boolean resultsReleased() {
        return status == ExamStatus.RESULTS_RELEASED || status == ExamStatus.ARCHIVED;
    }

    public void snapshotsRunning() {
        this.snapshotJobStatus = SnapshotJobStatus.RUNNING;
    }

    public void snapshotsFinished(boolean anyFailure) {
        this.snapshotJobStatus = anyFailure ? SnapshotJobStatus.PARTIAL_FAILURE : SnapshotJobStatus.COMPLETED;
    }

    public Instant snapshotsStartAt() {
        return window.snapshotsStartAt(snapshotLeadMinutes);
    }

    /** Whether candidates may still be added and snapshotted (PRD EXM-6): until the entry window closes. */
    public boolean acceptsCandidates() {
        return status == ExamStatus.SCHEDULED || status == ExamStatus.OPEN;
    }

    public List<ExamLifecycleEvent> drainEvents() {
        List<ExamLifecycleEvent> drained = List.copyOf(pendingEvents);
        pendingEvents.clear();
        return drained;
    }

    private void apply(ExamSettings s) {
        this.title = s.title();
        this.instructions = s.instructions();
        this.paperId = s.paperId();
        this.window = s.window();
        this.capabilities = s.capabilities().toNames();
        this.spotlightEnabled = s.spotlightEnabled();
        this.spotlightRadiusPx = (short) s.spotlightRadiusPx();
        this.releaseMode = s.releaseMode();
        this.visibility = s.visibility();
        this.floorTotalAtZero = s.floorTotalAtZero();
        this.snapshotLeadMinutes = (short) s.snapshotLeadMinutes();
        this.maxPauseMinutes = (short) s.maxPauseMinutes();
        this.evidenceRetentionDays = (short) s.evidenceRetentionDays();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new ExamRuleViolation(message);
        }
    }

    public ExamSettings settings() {
        return new ExamSettings(title, instructions, paperId, window, capabilities(), spotlightEnabled,
                spotlightRadiusPx, releaseMode, visibility, floorTotalAtZero, snapshotLeadMinutes, maxPauseMinutes,
                evidenceRetentionDays);
    }

    public UUID id() {
        return id;
    }

    public UUID paperId() {
        return paperId;
    }

    public String title() {
        return title;
    }

    public UUID ownerId() {
        return ownerId;
    }

    public ExamStatus status() {
        return status;
    }

    public ExamWindow window() {
        return window;
    }

    public CapabilitySet capabilities() {
        return CapabilitySet.fromNames(capabilities);
    }

    public boolean hasAccessCode() {
        return accessCodeHash != null;
    }

    public String accessCodeHash() {
        return accessCodeHash;
    }

    /** The pinned consent notice version, or empty when the exam needs no consent (PRD §5.6 step 7). */
    public Optional<String> consentVersion() {
        return Optional.ofNullable(consentVersion);
    }

    public int evidenceRetentionDays() {
        return evidenceRetentionDays;
    }

    public boolean spotlightEnabled() {
        return spotlightEnabled;
    }

    public int spotlightRadiusPx() {
        return spotlightRadiusPx;
    }

    public SnapshotJobStatus snapshotJobStatus() {
        return snapshotJobStatus;
    }

    public Instant publishedAt() {
        return publishedAt;
    }

    public Instant closedAt() {
        return closedAt;
    }

    public Instant createdAt() {
        return createdAt;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof Exam other && id != null && id.equals(other.id));
    }

    @Override
    public int hashCode() {
        return Exam.class.hashCode();
    }
}
