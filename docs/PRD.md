# PRD — Online Examination & Proctoring Platform

Status: Locked for implementation (v1.0)
Owner: Bharath
Companion docs: ARCHITECTURE.md (system design), CLAUDE.md (agent/coding conventions)

---

## 1. Purpose

A HackerRank/HirePro-style web platform for running timed, randomized, proctored assessments (MCQ, True/False, Fill-in-the-Blank, and multi-language coding) for cohorts of 100–300 concurrent candidates. It doubles as a showcase of rigorous OOAD in Java 21 / Spring Boot: every pattern used must solve a concrete problem described in this document.

### 1.1 Goals
- G1. Deliver exams fairly: server-authoritative timing, per-candidate randomization, zero loss of acknowledged answers.
- G2. Deter and detect malpractice with evidence, while keeping humans in the decision loop (no automated penalties from AI).
- G3. Stay usable on unstable campus Wi-Fi and commodity laptops.
- G4. Comply with India's DPDP Act 2023 for biometric-adjacent data (face images, screen captures): consent, purpose limitation, retention, erasure.
- G5. Keep the domain model clean, testable, and explainable (state machine, strategies, events, immutable versions).

### 1.2 Non-Goals
- Secondary/mobile camera of any kind (explicitly excluded in all phases).
- Firefox, Safari, mobile, and tablet support.
- Iris/gaze tracking.
- Automated score deduction or automated termination based on AI signals.
- Native lockdown browser / OS-level agents.
- SSO/SAML (enterprise single sign-on), payments, multi-tenancy, question marketplace. Google sign-in for individual accounts is in scope (AUTH-9).
- Subjective/essay questions and manual-marking workflows.

---

## 2. Roles & Permissions

| Capability | ADMIN | EXAMINER | PROCTOR | STUDENT |
|---|---|---|---|---|
| Manage users, roles, cohorts | Yes | No | No | No |
| Set candidate accommodations | Yes | Yes (own exams) | No | No |
| Author question banks & questions | No | Yes | No | No |
| Build papers, schedule exams | No | Yes | No | No |
| Assign proctors to exams | Yes | Yes (own exams) | No | No |
| Live monitor + warn/pause/resume/extend (P4) | Yes | No | Yes (assigned) | No |
| Terminate attempt | Yes | No | Yes (assigned, reason mandatory) | No |
| Work Human Review Queue | Yes | Yes (own exams) | Yes (assigned) | No |
| Invalidate attempt (review outcome) | Yes | Yes (own exams) | No | No |
| Regrade, release results | No | Yes (own exams) | No | No |
| View audit log | Yes | Own exams only | No | No |
| Take exams, view released results | No | No | No | Yes |
| Exercise DPDP rights (access/erasure request) | No | No | No | Yes |

"Own exams" = exams the examiner created or was added to as co-owner. UI calls STUDENT a "Candidate".

---

## 3. Glossary

- **Question / QuestionVersion**: A logical question with immutable published versions. Edits create a new version; old versions are never mutated once published.
- **Question Bank**: Named collection of questions, tagged by topic and difficulty.
- **Exam Paper**: Ordered sections; each section holds PaperItems.
- **PaperItem**: A slot in a section. Either a fixed reference to a QuestionVersion, or a pool rule ("pick N from bank X with tags T and difficulty D"). Carries marks, negative marks, and scoring policy.
- **Exam**: Paper + schedule + cohorts + configuration (capabilities, lockdown, spotlight, result release).
- **Attempt**: One candidate's sitting of one exam.
- **Paper Snapshot**: The frozen, per-attempt paper: resolved question versions, order, option permutation, seed. Generated before T0.
- **ProctoringCapability**: Individually toggled features (Section 5.4). Modes NONE / AI_ONLY / HUMAN_LIVE / HYBRID are UI presets over these flags.
- **Risk Flag**: A weighted, evidence-backed integrity signal. Flags never change scores directly.
- **Review Case**: A Human Review Queue item for one attempt.
- **T0**: Exam window start (`entryOpensAt`).

---

## 4. Phased Scope

| Phase | Theme | Contents |
|---|---|---|
| P1 | Core Exam Engine | Auth/RBAC, users, cohorts, banks, immutable versions, papers/PaperItems, pools, randomization, snapshots, server timer, section timers, idempotent autosave + IndexedDB buffer, MCQ/TF/FIB grading, negative marking, attempt state machine with optimistic locking, System Check page (including DPDP consent and baseline face capture), Chromium lockdown, tab/fullscreen/blur logging, screen-share presence enforcement, watermark, optional MCQ-only cursor spotlight, accommodations, result release, regrading, base risk flags + review queue for lockdown flags, Transactional Outbox → Kafka event backbone (attempt/exam lifecycle, audit), hash-chained audit log |
| P2 | Client-Side AI Proctoring | MediaPipe FaceLandmarker (face missing, multiple faces, head pose vs baseline), debounce, tracker heartbeat, MinIO presigned evidence pipeline, full Human Review Queue workflow, DPDP retention/purge and data-principal requests |
| P3 | Coding Engine | CodeQuestion authoring, Monaco editor, Judge0 (≥1.13.1, isolated) via Redis queue, rate-limited Run (sample tests) vs Submit (hidden tests), paste/keystroke telemetry + replay, post-exam JPlag similarity |
| P4 | Live Human Proctoring | LiveKit SFU (webcam + screen), simulcast grid vs focus view, track ended/mute detection, Proctor Dashboard, warn/pause/resume/extend/terminate (REST commands, STOMP push), candidate "raise hand" |

**Delivery plan (agreed 2026-11):** P1, then live human proctoring from P4 (LiveKit webcam + screen feeds, proctor grid/focus, proctor actions, raise hand, proctor-triggered snapshot evidence) together with the privacy parts of P2 (evidence pipeline for proctor captures, retention purge, data-principal requests). Client-side AI proctoring (the rest of P2), the coding engine (P3) and session video recording are **deferred to future work**; their requirements stay in this document unchanged.

Note: The outbox and Kafka backbone are P1 infrastructure. Grading, audit, notifications and review all depend on lifecycle events from day one (ARCHITECTURE.md AD-1/AD-2). P2 adds the evidence pipeline and AI flag producers on top of it.

---

## 5. Functional Requirements

Requirement IDs are stable. Each is tagged with its phase. "MUST" is mandatory for that phase's acceptance.

### 5.1 Authentication, Sessions, RBAC (P1)

- **AUTH-1** Login with email + password. Passwords hashed with a modern adaptive hash (bcrypt/argon2). Password reset is via single-use, time-limited token (15 min).
- **AUTH-2** Access JWT (TTL 15 min) and refresh token (TTL 8 h, rotating, server-side revocable) stored in `HttpOnly; Secure; SameSite=Strict` cookies. Tokens are never exposed to JavaScript.
- **AUTH-3** CSRF protection on all state-changing HTTP endpoints (double-submit token header). The STOMP CONNECT frame is authenticated from the cookie.
- **AUTH-4** RBAC enforced server-side on every endpoint and STOMP destination per Section 2. The UI hides unauthorized actions, but the UI is never the enforcement point.
- **AUTH-5** Brute-force protection: progressive delay and lockout after 5 failed logins per account per 15 min, plus a per-IP rate limit.
- **AUTH-6 Single-session lock per attempt**: An attempt can be active in exactly one browser session (Redis lock keyed by attemptId, refreshed by heartbeat, TTL 60 s).
  - A second session opening the same attempt while the lock is alive is blocked with "Exam open on another device."
  - If the lock has expired (no heartbeat for over 60 s), the new session may take over. This raises `DEVICE_CHANGE`, and the old session is force-disconnected on its next request.
  - A PROCTOR or ADMIN can force-release a lock (audited).
- **AUTH-7** Account deactivation immediately blocks new logins and revokes all sessions. A candidate deactivated mid-attempt continues until the attempt ends (no silent loss): the existing session, including refresh, stays usable while an attempt runs and is revoked when it ends. The event is flagged to the exam owner (`ACCOUNT_DEACTIVATED`).

### 5.2 Users & Cohorts (P1)

- **AUTH-8 Self sign-up (agreed 2026-11-29)**: anyone may create an account with full name, email and password (password rule as AUTH-1). A self-created account is always a STUDENT, active at once, and sees no exam until an ADMIN or EXAMINER adds it to a cohort. An address that already has an account (including an invited one) is refused with `EMAIL_TAKEN`. The address is not verified (no mail delivery yet); a later Google sign-in with the same address verifies it and discards the sign-up password (AUTH-9). Sign-up shares the `login:ip` rate limit.
- **AUTH-9 Google sign-in (agreed 2026-11-29)**: "Continue with Google" is the only social sign-in. It uses OpenID Connect (authorization code + PKCE + nonce); only a Google-verified email is accepted. The Google account is matched by its stable subject, then by email: an existing ACTIVE or INVITED account is linked (an invited one becomes ACTIVE; an unverified self sign-up loses its password and sessions first, so a pre-registered address cannot be kept by whoever typed it); an unknown address becomes a new STUDENT. DEACTIVATED and ANONYMIZED accounts and accounts linked to a different Google account are refused. The button is shown only when the server has a Google client configured. Sessions are the same cookies as AUTH-2.

- **USR-1** ADMIN creates users individually or by CSV import (columns: name, email, role, externalId, cohort codes).
  - Import is validated as a whole file first. Per-row errors are reported, and no partial import happens unless the admin chooses "import valid rows."
  - Duplicate emails are rejected.
- **USR-2** New users receive an invite (set-password link valid 72 h) via in-app link generation. SMTP delivery is optional when configured.
- **USR-3** Cohorts (batches/groups) are named, have a unique code, and contain STUDENT users. A candidate may belong to many cohorts.
- **USR-4** Candidate profile holds an optional default accommodation (Section 5.12) that pre-fills per-exam accommodations.
- **USR-6 Personal details (agreed 2026-11-29)**: every user can add and edit, on their own profile page, an optional gender (Male, Female, Non-binary, Prefer not to say, or a self-description up to 50 characters), an Indian mobile contact number (+91 and ten digits starting 6-9) and a college name (2-150 characters). Name, email, roll number and role remain admin-managed. The audit records which fields changed, never their values. The details are part of the DPDP export and are erased with the account (PRV-3). They are not shown on the pre-test details step (SYS-4), which stays as it is.
- **USR-5** Users are never hard-deleted while referenced by attempts. Deactivation is a soft state. DPDP erasure is handled by anonymization (Section 5.14).

### 5.3 Question Banks & Questions (P1; CodeQuestion in P3)

- **QB-1** EXAMINER creates banks and questions. Each question has: type, stem (sanitized rich text/Markdown with images), tags, difficulty (EASY/MEDIUM/HARD), default marks, and a type-specific payload.
- **QB-2 Types and payloads**

| Type | Payload | Answer model | Phase |
|---|---|---|---|
| MCQ_SINGLE | 2–10 options with stable optionIds; exactly 1 correct | one optionId | P1 |
| MCQ_MULTI | 2–10 options; ≥1 correct; scoring policy | set of optionIds | P1 |
| TRUE_FALSE | correct boolean | boolean | P1 |
| FILL_BLANK | 1–5 blanks; per blank: list of accepted answers + match mode EXACT / CASE_INSENSITIVE / REGEX; trimWhitespace (default true); collapseInnerWhitespace (default true) | ordered list of strings | P1 |
| CODE | allowed languages, starter code per language, sample tests (visible), hidden tests (stored separately, weighted), CPU time limit, memory limit, max source size | language + source | P3 |

- **QB-3 Validation per type** (QuestionValidator) on save:
  - Option count bounds, and no duplicate option text.
  - Correct-answer cardinality.
  - FIB regex:
    - Must compile.
    - Is anchored automatically (full match).
    - Pattern length ≤ 200.
    - Is rejected if it fails a catastrophic-backtracking check: a timed evaluation against adversarial probe strings, plus a 50 ms per-match execution cap at grading time.
  - CODE: at least 1 sample and at least 1 hidden test, limits within platform maxima, and the starter code compiles (P3).
- **QB-4 Versioning**:
  - Questions move through `DRAFT → PUBLISHED`. Publishing freezes a QuestionVersion.
  - Editing a published question creates version n+1 as DRAFT. Published versions are immutable at the database level (no UPDATE path).
  - Questions can be ARCHIVED (hidden from new papers), never deleted if referenced.
- **QB-5** Import/export of banks as JSON. The polymorphic payload is discriminated by `type`, and every imported item runs through its QuestionValidator.
- **QB-6** Answer keys and hidden tests are never sent to any STUDENT-facing endpoint. This is enforced by separate read models, not by field filtering.
- **QB-8 Archive and delete banks (agreed 2026-11-30)**: the bank's owner can archive a bank (hidden from the library list and the paper editor's pickers; papers and exams that use it are unaffected) and restore it. The owner can delete a bank permanently, with all its questions, only while no paper uses any of them (FIXED item, POOL drawing from the bank, frozen pool member or grading override); otherwise the delete is refused with `BANK_IN_USE`, naming the papers. The database enforces the same rule for published questions (invariant 5 still forbids changing them).
- **QB-7** Preview: an examiner can preview any version exactly as a candidate would see it, including the shuffle and the spotlight if enabled.

### 5.4 Exam Papers & Exams (P1)

- **PAP-1** A paper has 1–10 ordered sections.
  - Each section has: title, instructions, an optional section duration, navigation mode (FREE within section), and shuffleItems (bool).
  - Sections are always sequential. Leaving a section locks it.
  - FREE navigation is the default when there is only one section.
- **PAP-2** A PaperItem is either:
  - FIXED: references a specific PUBLISHED QuestionVersion, or
  - POOL: bank + tag filter + difficulty filter + count N. At creation, validation requires that the matching pool size is at least N.
- **PAP-3** Per PaperItem scoring:
  - marks (>0) and negativeMarks (≥0, ≤ marks).
  - For MCQ_MULTI, a policy: ALL_OR_NOTHING, or PARTIAL (marks × correctSelected/totalCorrect, zero if any incorrect option is selected).
  - Unanswered items always score 0, never negative.
- **PAP-5 Archive and delete papers (agreed 2026-11-30)**: the owner can archive a paper (hidden from the paper list and the exam form) and restore it. Only a DRAFT paper can be deleted; a FROZEN paper belongs to a published exam and is refused with `PAPER_FROZEN`. The UI also refuses to delete a draft paper that a draft exam still points at.
- **Lists by date (agreed 2026-11-30)**: the library and papers are grouped by the day they were created, exams by the day they open. Today's items (and any exam still OPEN) are shown first and expanded; every other day is a collapsed group; archived items come last. Exam statuses carry an explanation and the next step.
- **PAP-4** shuffleOptions per PaperItem (default true for MCQ). TRUE_FALSE is never shuffled.
- **EXM-1 Exam fields**:
  - paper, title, instructions, cohorts and/or individual candidates.
  - `entryOpensAt` (T0), `entryClosesAt` (latest start), `hardCloseAt` (window end).
  - duration (minutes), optional accessCode, proctor assignments.
  - capabilities (EnumSet), lockdown settings, spotlightEnabled, resultReleaseMode, resultVisibility, snapshotLeadMinutes (default 30, range 10–120), maxPauseMinutes (default 15).
- **EXM-2 Capabilities**:

| Capability | Meaning | Phase |
|---|---|---|
| LOCKDOWN | Fullscreen enforcement, tab/blur detection, clipboard/context-menu block | P1 |
| SCREEN_SHARE_REQUIRED | Full-monitor share must be active throughout | P1 |
| WEBCAM_REQUIRED | Webcam must be active; baseline face captured | P1 |
| AI_FACE_MONITORING | MediaPipe face/multi-face/head-pose flags (requires WEBCAM_REQUIRED) | P2 |
| EVIDENCE_SNAPSHOTS | Webcam + screen frame captured on flag events (requires WEBCAM_REQUIRED or SCREEN_SHARE_REQUIRED) | P2 |
| LIVE_PROCTORING | Streams to LiveKit; proctor controls (requires WEBCAM_REQUIRED + SCREEN_SHARE_REQUIRED) | P4 |

  Presets: NONE = {}; AI_ONLY = {LOCKDOWN, SCREEN_SHARE_REQUIRED, WEBCAM_REQUIRED, AI_FACE_MONITORING, EVIDENCE_SNAPSHOTS}; HUMAN_LIVE = {LOCKDOWN, SCREEN_SHARE_REQUIRED, WEBCAM_REQUIRED, LIVE_PROCTORING}; HYBRID = union of AI_ONLY and HUMAN_LIVE. Dependency violations are rejected at save.
- **EXM-3 Time validation**:
  - `entryOpensAt < entryClosesAt ≤ hardCloseAt`.
  - `hardCloseAt − entryOpensAt ≥ duration`.
  - `entryOpensAt` must be in the future at publish.
  - All times are stored in UTC and displayed in the viewer's timezone (IST default).
- **EXM-4 Publishing** (DRAFT → SCHEDULED) requires:
  - a valid paper with all versions PUBLISHED,
  - pool sizes satisfied,
  - at least 1 candidate,
  - at least 1 proctor if LIVE_PROCTORING is set,
  - and the paper becomes frozen.
  - The candidate set of every POOL item is materialized at publish. Snapshots sample only from that frozen set, so questions published later never enter the exam.
  - Unpublishing (SCHEDULED → DRAFT) is allowed only before snapshot generation begins.
- **EXM-5** Exam lifecycle per Section 7.2. Cancelling notifies candidates and voids pending attempts (they stay NOT_STARTED and the exam is marked CANCELLED).
- **EXM-6** Candidates added after snapshot generation get a snapshot generated on demand when they reach READY.
- **EXM-7 Access code**: if set, it is required at READY → IN_PROGRESS. 5 wrong entries lock entry for 5 min (rate-limited).

### 5.5 Randomization & Paper Snapshots (P1)

- **SNP-1** At `entryOpensAt − snapshotLeadMinutes`, a job generates a Paper Snapshot for every eligible candidate:
  - It resolves POOL items by random sampling without replacement within the attempt. The same question never appears twice in one attempt, even across pools.
  - It applies item shuffle (if enabled) and option permutation.
  - It records the seed.
  - It stores the snapshot as a source-of-truth row in PostgreSQL and warms the Redis cache.
- **SNP-2** The snapshot pins exact QuestionVersion IDs. Grading and regrading always use the pinned versions, never "latest".
- **SNP-3** The job is idempotent: re-running it skips existing snapshots. Progress is visible to the examiner (generated / total, failures with reasons). Failures block those candidates' start with a clear message, and the examiner can retry.
- **SNP-4** Options are delivered with per-attempt opaque IDs mapped to stable optionIds in the snapshot. The client never sees stable IDs or correctness.
- **SNP-5** Content delivery is per section: only the current section's items are delivered. Future sections are fetched on entry, and locked sections become read-only.

### 5.6 System Check (P1; AI baseline extended in P2)

The mandatory pre-exam page. Candidates may run it from `entryOpensAt − 60 min` until `entryClosesAt`. Passing it moves the attempt NOT_STARTED → READY and stamps `checkValidUntil = now + 60 min`. Starting after expiry requires a quick re-check, which skips steps whose devices are unchanged.

Steps (each shows pass/fail with remediation text):

| # | Check | Pass condition | Failure remediation |
|---|---|---|---|
| 1 | Browser | Desktop Chrome or Edge, version ≥ last 2 major releases; not mobile UA; required APIs present (getDisplayMedia, Fullscreen, IndexedDB, WebSocket, screen.isExtended) | "Install latest Chrome or Edge on a laptop/desktop." |
| 2 | Network | WebSocket connects; measured RTT < 500 ms; downlink ≥ 1 Mbps (≥ 2 Mbps if LIVE_PROCTORING) via a timed fetch of a test payload | Switch network; contact proctor |
| 3 | Clock | Client/server offset measured and recorded (informational; server time is authoritative) | — |
| 4 | Displays | `screen.isExtended === false`. Window Management permission requested to read it accurately. | "Disconnect external/extended displays, including HDMI dummy plugs, then re-check." |
| 5 | Webcam (if WEBCAM_REQUIRED) | getUserMedia video succeeds; live frames render; resolution ≥ 640×480 | OS camera privacy settings guide (Windows/macOS) |
| 6 | Screen share (if SCREEN_SHARE_REQUIRED) | getDisplayMedia succeeds and `track.getSettings().displaySurface === "monitor"` | "Choose 'Entire screen'." On macOS: guide to grant Screen Recording permission and restart the browser |
| 7 | DPDP consent (if any of WEBCAM_REQUIRED / SCREEN_SHARE_REQUIRED / AI_FACE_MONITORING / EVIDENCE_SNAPSHOTS / LIVE_PROCTORING) | Candidate affirmatively accepts a notice listing: data collected, purposes, who sees it, retention period, rights, grievance contact. Consent is versioned and stored with a timestamp. | Declining blocks the proctored exam and shows the exam owner's contact. No dark patterns: Decline is an equal-weight button. |
| 8 | Baseline face (if WEBCAM_REQUIRED) | Exactly 1 face detected, frontal (yaw/pitch within ±15°), adequate brightness. Baseline image + pose captured and stored as evidence. P2: head-pose baseline vector computed. | Lighting/position guidance |
| 9 | Fullscreen (if LOCKDOWN) | Fullscreen entered successfully | — |

- **SYS-1** The check is re-runnable without limit and is not itself an exam event. Results are stored per attempt (pass/fail per step, browser, OS, measured bandwidth).
- **SYS-2** Media streams acquired in the System Check are kept alive into the exam (same page session) so the candidate doesn't see repeated permission prompts. A full page reload requires re-acquiring them, with a short re-check of steps 4–6 and 9.
- **SYS-3** Known limitation: mirrored displays and devices that report as non-extended cannot be detected. This is documented in the candidate notice and Section 12.
- **SYS-4** Before the System Check, the candidate sees a read-only details step with their registered name, email and roll number (external ID, when set), and the exam's title, duration and entry window. Nothing on it is editable: corrections go through the exam owner. The candidate must tick a versioned honesty declaration (the server owns the wording) to continue. The declaration is recorded in the audit log with its version and the SHA-256 of the text shown. It is not a DPDP consent and never changes the attempt's state.
- **SYS-5** The pre-test flow opens with an instructions step: the platform's standard rules (timed test that cannot be paused, stable connection), then the exam's own instructions, then the test format: each of the candidate's sections with its question count, taken from their paper snapshot (generated on demand as in F22). Titles and counts only: no question content before Start.

### 5.7 Attempt Delivery & Timing (P1)

- **ATT-1** Start (READY → IN_PROGRESS) requires:
  - now ∈ [entryOpensAt, entryClosesAt] (accommodated candidates: same entry window),
  - a valid check,
  - the access code if set,
  - the single-session lock acquired,
  - a snapshot present, and
  - consent recorded where required.
- **ATT-2 Deadline**:
  - Server-computed: `deadline = min(startedAt + duration + extraTime, hardCloseAt + extraTime) + totalPausedTime + grantedTime`.
  - extraTime comes from accommodations. grantedTime comes from proctor/admin "extend time" actions (audited, with a reason).
  - The deadline is persisted and recomputed only on pause/resume/extend.
- **ATT-3 Section timers**: on entering a timed section, `sectionDeadline = min(now + sectionDuration × accommodationFactor, attempt deadline)`. On section expiry, the section auto-locks and the candidate advances. Unused section time is not carried over.
- **ATT-4 Client timer display**: the client renders `deadline − (clientNow + measuredOffset)`, re-syncing the offset every 60 s via heartbeat. Display drift ≤ 1 s. Client time never decides anything.
- **ATT-5 Auto-submit**: a server scheduler transitions IN_PROGRESS → AUTO_SUBMITTED at the deadline (within 5 s). The client also triggers a submit at 0, but the server action is authoritative. Disconnected candidates are auto-submitted with their last acknowledged answers.
- **ATT-6 Disconnects do not stop the clock**: the timer is wall-clock. A proctor/admin may grant compensatory time (ATT-2).
- **ATT-7 Navigation**: question palette shows states (not visited / visited / answered / marked for review) within the current section. "Mark for review" is cosmetic and doesn't affect grading.
- **ATT-8 Manual submit**: a confirmation dialog shows unanswered and marked counts and pending (unsynced) saves. Submit is blocked until the IndexedDB buffer flushes, or 10 s pass. After that, the candidate may submit anyway, with a warning that unsynced answers will be lost.
- **ATT-9 Post-submit**: a confirmation screen with a submission receipt ID and server timestamp. Media tracks are stopped and fullscreen is released.

### 5.8 Autosave & Offline Resilience (P1)

- **SAV-1** Each answer change is debounced (800 ms) and saved via an idempotent `PUT /attempts/{id}/answers/{itemId}` with a monotonically increasing per-item `clientSeq`.
  - The server stores the answer only if `clientSeq > storedSeq` (last-writer-wins by sequence, not by arrival).
  - It returns an acknowledgment only after the database commit.
- **SAV-2** Every change is first written to IndexedDB (keyed by attemptId + itemId) with its clientSeq and an `acked` flag. On reconnect, unacked entries are flushed in sequence order with exponential backoff (1 s → 30 s cap).
- **SAV-3** UI shows a persistent sync indicator: All saved / Saving… / Offline — N answers pending.
- **SAV-4** The server rejects saves when the attempt is not IN_PROGRESS, when the item's section is locked, or when the item is not in the snapshot.
- **SAV-5 Grace window**: saves received ≤ deadline + 5 s are accepted (in-flight tolerance). Later saves are rejected and stored in `late_answer_submissions` with the payload and receipt time, and `LATE_SYNC_REJECTED` (informational) is raised. The examiner may accept or ignore them during review (audited). They are never auto-merged.
- **SAV-6** On page reload, the client rehydrates from the server's acknowledged answers. Any IndexedDB entries with a higher clientSeq are re-flushed. IndexedDB for an attempt is cleared after the submit acknowledgment.
- **SAV-7** Answer payload validation: optionIds must belong to the item's delivered option set. FIB blank count must match, and each value is ≤ 500 chars. Malformed payloads are rejected with 400 and do not count as answered.

### 5.9 Lockdown & Browser Telemetry (P1)

Active when the LOCKDOWN capability is set.

- **LCK-1 Fullscreen**: the exam renders only in fullscreen.
  - On exit, a blocking overlay appears ("Return to fullscreen") and `FULLSCREEN_EXIT` is raised.
  - The timer keeps running (no incentive to exit).
  - Re-entry needs a user gesture (a button on the overlay).
- **LCK-2 Tab/window**:
  - `visibilitychange → hidden` lasting > 2 s raises `TAB_SWITCH` with its duration.
  - `window.blur` without visibility loss lasting > 2 s raises `WINDOW_BLUR`.
  - Events during known benign windows (the System Check's permission/picker dialogs, the first 3 s after exam start) are suppressed.
- **LCK-3 Clipboard & context menu**: copy/cut/paste and the context menu are blocked on non-code content, and attempts raise `CLIPBOARD_ATTEMPT` (low weight, aggregated). Text selection on question content is disabled.
- **LCK-4 Shortcuts**: common shortcuts (print, save, view-source, find) are intercepted where the browser allows it. This is a deterrent only; no flags beyond LCK-3.
- **LCK-5 Display change**: the `screen.onchange`/`isExtended` transition to true mid-exam raises `EXTENDED_DISPLAY_DETECTED` and shows a blocking overlay until resolved.
- **LCK-6 Screen share (SCREEN_SHARE_REQUIRED)**:
  - If the track `ended` event fires, or `mute` persists > 5 s, `SCREEN_SHARE_ENDED` is raised and a blocking overlay requires re-sharing.
  - The new track must pass the `displaySurface === "monitor"` check.
  - The timer keeps running.
- **LCK-7 Webcam (WEBCAM_REQUIRED)**: same as LCK-6 for the camera track, with `CAMERA_ENDED`.
- **LCK-8 Debounce**: the client merges repeated events of the same code within 10 s into one event with count and total duration, and batches telemetry to the server every 5 s or immediately for HIGH/CRITICAL codes.
- **LCK-9 Blocking overlays** hide question content entirely (not blurred) while shown.

Design note: blocking overlays are client-side and don't change attempt state. Only humans pause attempts (PAUSED_BY_PROCTOR). This stops candidates from freezing the timer by revoking permissions.

### 5.10 Watermark & Cursor Spotlight (P1)

- **WMK-1** All exam screens (question area, options, editor in P3) show a diagonal, repeating, low-opacity (8–12%) watermark containing: candidate name, candidate externalId, current server time (HH:MM, refreshed every 60 s), and the server-observed client IP.
- **WMK-2** The watermark position/offset shifts every 60 s. It is rendered so it appears in photos and screenshots and does not block interaction (pointer-events disabled).
- **WMK-3** A tamper check (DOM mutation observer + periodic computed-style check) raises `WATERMARK_TAMPERED` if the layer is removed, hidden, or made fully transparent. This is a deterrent only; a determined user can defeat it (Section 12).
- **SPT-1** If `spotlightEnabled`, MCQ_SINGLE/MCQ_MULTI/TRUE_FALSE stems and options are masked except within a circular region (default radius 120 px, configurable 80–200) following the pointer. Other question types are never spotlighted.
- **SPT-2** The spotlight is automatically disabled for any candidate with an accessibility accommodation flag (Section 5.12), regardless of the exam setting.
- **SPT-3** Option selection works anywhere on the option row, not only inside the spotlight.
- **SPT-4** The spotlight is a UX deterrent, not a security control. Content is still present client-side (Section 12).

### 5.11 Grading (P1; CODE in P3)

- **GRD-1** On SUBMITTED / AUTO_SUBMITTED / TERMINATED, the attempt moves to GRADING. Each answered item is graded by the GradingStrategy for its type, against its pinned QuestionVersion.
- **GRD-2 Rules**:
  - MCQ_SINGLE / TRUE_FALSE: correct → marks; incorrect → −negativeMarks; unanswered → 0.
  - MCQ_MULTI: per PaperItem policy (PAP-3). Negative marks apply only under ALL_OR_NOTHING when the answer is wrong.
  - FILL_BLANK: each blank is normalized per its settings, then matched against any accepted answer. Score = marks × matchedBlanks/totalBlanks. Negative marks apply only if all blanks are wrong and at least one was answered. Regex matches time out at 50 ms; a timeout counts as not matched and is logged.
  - CODE (P3): Section 5.16.
- **GRD-3** Section and total scores are computed. Totals may be negative and are shown as-is (the examiner may choose "floor at 0" per exam; default off).
- **GRD-4** GRADING → GRADED when all items are evaluated. CODE items pending Judge0 hold the attempt in GRADING (P3).
- **GRD-5** Graded results include per-item: awarded marks, max marks, and the strategy's explanation (e.g., "2/3 blanks matched").
- **GRD-6 Regrading**:
  - The examiner corrects an answer key or scoring policy for a PaperItem in a specific exam. This creates an exam-scoped grading override (the QuestionVersion stays immutable).
  - All affected attempts move GRADED → GRADING → GRADED.
  - Score history is retained per attempt (old score, new score, reason, actor, time).
  - Regrade after results are released notifies the affected candidates.
- **GRD-7** Invalidated attempts (review outcome) keep their computed score internally but show "Invalidated" to the candidate and are excluded from rankings/exports by default.

### 5.12 Accommodations (P1)

- **ACC-1** Per candidate per exam: extraTime (minutes, or % of duration; max +100%), accessibilityMode (bool), notes (visible to proctors).
- **ACC-2** extraTime extends both the attempt deadline and the effective hard close for that candidate (ATT-2). Section durations scale by the same factor.
- **ACC-3** accessibilityMode disables the spotlight, enlarges base font, and ensures every exam control is keyboard-operable with visible focus.
- **ACC-4** Accommodation changes after an attempt starts are allowed only for extraTime increases. They are audited and recompute the deadline.

### 5.13 Risk Flags & Human Review Queue (P1 base; P2 full)

- **FLG-1** Every flag has: code, source (CLIENT / SERVER / REVIEWER / POST_EXAM), timestamp (server receipt time + client-reported time), duration, count, evidence references, and weight.
- **FLG-2 Catalog**:

| Code | Trigger | Weight | Severity | Phase |
|---|---|---|---|---|
| TAB_SWITCH | Hidden > 2 s | 5 | MEDIUM | P1 |
| WINDOW_BLUR | Blur > 2 s without hide | 3 | LOW | P1 |
| FULLSCREEN_EXIT | Left fullscreen | 5 | MEDIUM | P1 |
| CLIPBOARD_ATTEMPT | Blocked copy/cut/paste/context menu | 1 | LOW | P1 |
| EXTENDED_DISPLAY_DETECTED | isExtended became true | 20 | HIGH | P1 |
| SCREEN_SHARE_ENDED | Share track ended/muted > 5 s | 15 | HIGH | P1 |
| CAMERA_ENDED | Camera track ended/muted > 5 s | 15 | HIGH | P1 |
| WATERMARK_TAMPERED | Layer removed/hidden | 25 | CRITICAL | P1 |
| HEARTBEAT_LOST | 3 consecutive missed 15 s heartbeats while IN_PROGRESS | 10 | MEDIUM | P1 |
| DEVICE_CHANGE | Session takeover (AUTH-6) | 15 | HIGH | P1 |
| LATE_SYNC_REJECTED | Save after grace | 0 | INFO | P1 |
| ACCOUNT_DEACTIVATED | Candidate's account deactivated during a running attempt (AUTH-7) | 0 | INFO | P1 |
| FACE_MISSING | No face ≥ 5 s | 8 | MEDIUM | P2 |
| MULTIPLE_FACES | > 1 face ≥ 3 s | 20 | HIGH | P2 |
| HEAD_POSE_DEVIATION | Yaw/pitch beyond baseline ± threshold (default 30°/20°) ≥ 5 s | 4 | LOW | P2 |
| TRACKER_SILENT | AI heartbeat reports 0 processed frames for ≥ 30 s, or AI heartbeat absent while page heartbeat present | 20 | HIGH | P2 |
| LARGE_EXTERNAL_PASTE | Paste into editor ≥ 80 chars not originating from the editor's own copy buffer | 15 | HIGH | P3 |
| CODE_SIMILARITY | JPlag similarity ≥ threshold (default 70%) with another attempt | 25 | CRITICAL | P3 |
| PROCTOR_WARNING | Proctor issued warning | 0 | INFO | P4 |

- **FLG-3 Risk score**: the sum of weights. Each code's contribution is capped at 3× its weight, so one noisy signal can't dominate. Bands: LOW < 20, MEDIUM 20–49, HIGH ≥ 50. Any CRITICAL flag forces HIGH.
- **FLG-4** Flags and risk score never modify marks and never change attempt state automatically.
- **REV-1** A Review Case is auto-created when an attempt reaches band MEDIUM or higher, or receives any CRITICAL flag. Examiners can open cases manually.
- **REV-2** Queue is sorted by band (HIGH first), then flag count, then submission time. Filters: exam, band, code, status, assignee.
- **REV-3 Case view**: timeline of flags with evidence thumbnails (P2), baseline image, system-check results, answer timeline (save events), keystroke replay (P3), similarity pairs (P3), proctor notes (P4), late submissions.
- **REV-4** Case states: OPEN → IN_REVIEW (claimed) → RESOLVED. A claimed case auto-releases after 30 min without activity.
- **REV-5** Outcomes (note mandatory): CLEARED, WARNING_RECORDED, INVALIDATED. INVALIDATED requires EXAMINER or ADMIN. A PROCTOR may recommend it, which escalates the case to the exam owner. Outcomes are audited and can be reopened by ADMIN with a reason.
- **REV-6** Per-flag dismissal ("false positive") with reason. Dismissed flags are excluded from the displayed risk score but kept in the audit log.

### 5.14 Evidence, Privacy & DPDP (P1 consent; P2 pipeline/retention)

- **EVD-1 (P2)** On HIGH/CRITICAL flags and on MEDIUM flags (sampled at most 1 per code per 60 s), the client captures a compressed webcam frame (≤ 640 px wide, JPEG q≈0.6) and/or screen frame (≤ 1280 px wide). It uploads them directly to object storage via a server-issued presigned POST policy. The policy has a 60 s TTL, one server-generated unique object key, and conditions enforced by the storage server: `Content-Type = image/jpeg` and `content-length-range 1..512000`. It then confirms the upload by reference, and the server HEAD-verifies the object. Presigned URLs cannot be made strictly single-use, so reuse is bounded by the TTL plus the unique key. Only the object that is HEAD-verified at confirmation is registered as evidence.
- **EVD-2** Upload failures retry 3× with backoff and are otherwise dropped. The flag stands without evidence and is marked "evidence missing." Evidence is never routed through the application server.
- **EVD-3** Evidence is viewable only by roles with review access for that exam, via short-lived presigned GET URLs (5 min). Each view is audit-logged.
- **PRV-1** Consent records: consent version, text hash, timestamp, attemptId, IP. Changing the notice text creates a new version.
- **PRV-2 (P2)** Retention: evidence images and baseline images are purged N days after results are released (exam-level setting, default 90, range 30–180), or after the related review case resolves, whichever is later. A purge job runs daily. A storage lifecycle rule deletes any evidence object older than 200 days regardless, as a backstop if release never happens. Audit entries keep metadata (flag code, time, purge record) but no images. Audit metadata is retained for 36 months, then archived (never row-deleted).
- **PRV-3 (P2)** Data-principal requests: a candidate can request an export of their personal data (profile, attempts, scores, flags, evidence list) and request erasure.
  - Erasure anonymizes the profile (name/email replaced) and deletes evidence.
  - Erasure is deferred while the account has an open review case or an unreleased result, and the deferral is shown to the candidate with a reason.
  - Requests and their completion are audited, with a 30-day SLA indicator in the admin UI.
- **PRV-4** No biometric templates (face embeddings) are persisted. Head-pose baseline numbers are stored per attempt and purged with the evidence.

### 5.15 Audit Log & Outbox (P1)

- **AUD-1** Append-only audit log of security- and fairness-relevant actions. Each entry records: actor, role, action, target, before/after summary, reason, time, IP.
  - Covered actions: logins (success/fail), role changes, question publish, exam publish/cancel, snapshot generation, attempt transitions, pause/resume/extend/terminate, lock force-release, accommodation changes, regrades, result release, review outcomes, flag dismissals, evidence views, DPDP requests, purge runs.
- **AUD-2** No UPDATE/DELETE path in the application. The database role used by the app has INSERT/SELECT only on audit tables. Each entry stores the hash of the previous entry (hash chain) so tampering is detectable. An admin "verify chain" action reports the result.
- **AUD-3 (P1)** Audit-critical domain events (attempt transitions, flags, review outcomes, regrades) are written to a transactional outbox in the same transaction as the state change. A single leader-elected relay publishes them to Kafka in per-attempt order. Consumers (audit writer, grading, risk aggregator, proctor alerts) receive at-least-once delivery and are idempotent by eventId.

### 5.16 Coding Questions (P3)

- **COD-1** Languages (initial): Java 21, Python 3.11+, C++17, JavaScript (Node LTS). They are configured per question as a subset of the platform list.
- **COD-2** Editor: Monaco with syntax highlighting, language switcher (starter code loads per language; switching keeps per-language drafts), reset to starter (with confirm). Autosave follows Section 5.8, with the language + source as the answer.
- **COD-3 Run**: executes against sample tests only and shows stdout, stderr, compile errors, verdict, time, and memory.
  - Rate limits: 1 Run per 10 s per candidate, max 40 Runs per question per attempt. Limits are shown in the UI.
  - Custom stdin is allowed.
- **COD-4 Submit**: queues evaluation against all hidden tests. Per-test results show only verdict and pass/fail counts; hidden inputs/outputs are never revealed.
  - Rate limit: 1 Submit per 30 s per question, max 10 per question.
  - The last Submit's result is the scored result.
- **COD-5 Final evaluation**: at attempt end, any CODE item whose latest saved source differs from the last submitted source (or that was never submitted) is evaluated automatically against hidden tests, and that result is scored. The rule: the final saved code is what counts.
- **COD-6 Scoring**: marks × (sum of passed test weights / total weights). Compile error → 0. No negative marks for CODE.
- **COD-7 Execution limits**: CPU time per test (default 2 s, max 10 s), wall time 2× CPU, memory (default 256 MB, max 512 MB), source ≤ 64 KB, output ≤ 64 KB (truncated beyond), no network, no filesystem persistence.
- **COD-8 Queueing**: Runs and Submits use separate Kafka queues, so Run bursts never delay scored Submits. A global concurrency cap (Run and Submit pools) protects the Judge0 worker pool regardless of how many app instances run. The candidate sees "Queued…/Evaluating…".
  - Judge0 unavailability: Runs fail fast with "Execution temporarily unavailable."
  - Submits and final evaluations retry automatically with increasing backoff (about 13 minutes in total). After that, the item is marked EVALUATION_FAILED and surfaced to the examiner. An ADMIN can re-trigger evaluation (dead-letter re-drive) once Judge0 recovers.
  - The attempt stays in GRADING until every code item is scored or explicitly failed.
- **TEL-1** Editor telemetry: batched (5 s) change events (offset, inserted length, deleted length, timestamp), paste events (length, internal vs external), language switches, Run/Submit events. Raw source snapshots are taken every 30 s while the source is changing.
- **TEL-2** The internal copy buffer is tracked. A paste matching the editor's last internal copy is internal. Anything else ≥ 80 chars raises `LARGE_EXTERNAL_PASTE`. Paste is not blocked in the editor (blocking it breaks normal editing and is easily bypassed); it is observed.
- **TEL-3** Reviewers can replay the coding session: a time-scrubbable reconstruction from snapshots + change events, with paste events highlighted.
- **SIM-1** When the exam reaches CLOSED (all attempts terminal, RES-5), JPlag runs per question per language across all final submissions. Starter code is excluded as a base template. Pairs ≥ threshold raise `CODE_SIMILARITY` on both attempts, linking the pair and a side-by-side diff view.

### 5.17 Live Proctoring (P4)

- **LIV-1** With LIVE_PROCTORING, the candidate publishes webcam (simulcast: low ~ 160p/5 fps, high ~ 480p/15 fps) and screen (low ~ 1 fps/≤ 720p, high ~ 5 fps/1080p) to an exam room on the SFU. Join tokens are issued by the backend, scoped to the room and role, and expire with the attempt.
- **LIV-2** Proctors are assigned candidates (recommended ≤ 30 per proctor; the system warns above this, hard cap 50).
  - Grid view subscribes to low layers only. Focus view on one candidate switches to high layers and audio, if enabled (default off).
  - Tiles show name, state, risk band, last flag, and connection quality.
- **LIV-3 Proctor actions** (issued as idempotent REST commands, pushed to the candidate over STOMP, audited, reflected within 2 s; a concurrent conflicting action gets 409 with the current state):
  - **Warn**: a message appears in a modal the candidate must acknowledge. Raises PROCTOR_WARNING.
  - **Pause**: IN_PROGRESS → PAUSED_BY_PROCTOR. Candidate content is hidden and the timer is frozen. Reason required.
  - **Resume**: back to IN_PROGRESS. The deadline extends by the pause duration.
  - **Extend time**: minutes + reason.
  - **Terminate**: confirmation + mandatory reason. Results in TERMINATED.
  - **Add note**: added to the review case.
- **LIV-4 Pause limits**: maxPauseMinutes per pause (default 15). On expiry, the attempt auto-resumes, the proctor is alerted, and the event is audited. This prevents indefinite limbo if the proctor disconnects.
- **LIV-5** Candidate "Raise hand" sends a request to assigned proctors with a free-text message (≤ 200 chars). Proctors can reply via Warn-style messages (non-flagging "Message" variant).
- **LIV-6** If the SFU connection drops, the client reconnects with backoff. Persistent failure (> 60 s) raises `SCREEN_SHARE_ENDED`/`CAMERA_ENDED`-equivalent connection flags only if the local tracks also ended; a pure network loss raises HEARTBEAT_LOST instead. The exam continues; live streaming is best-effort.
- **LIV-7** No recording of live streams in v1 (storage/DPDP cost). Evidence comes from EVD snapshots and proctor-triggered "Capture now" (stored as evidence).
- **LIV-8** If a proctor disconnects, candidates are unaffected. Other assigned proctors or the ADMIN see the unattended candidates highlighted.

### 5.18 Results & Reporting (P1)

- **RES-1** resultReleaseMode:
  - MANUAL (examiner clicks release).
  - AT_HARD_CLOSE (automatic after the window and all extensions end and grading completes).
  - AFTER_REVIEW (automatic once no OPEN/IN_REVIEW cases remain for the exam). Attempts with unresolved cases are withheld individually ("Under review").
- **RES-2** resultVisibility: SCORE_ONLY, SECTION_BREAKDOWN, or FULL_REVIEW (questions, candidate answers, correct answers; code hidden-test details never shown). Correct answers become visible only through the released result, i.e. after the whole exam closed and results were released, never during or right after an individual attempt.
- **RES-3** Examiner dashboard per exam: attempt counts by state, absent (never started, derived), score distribution, per-item difficulty index and discrimination (upper/lower 27%), flag summary, and review progress.
- **RES-4** CSV export of results, honoring invalidation and withheld status.
- **RES-5** The exam reaches CLOSED only after all attempts are terminal (graded or never started at hardClose + max extension).

---

## 6. Key User Flows

### 6.1 Candidate (happy path, P1–P2)
1. Logs in and sees upcoming exams with countdowns and requirements ("Webcam + screen share required, Chrome/Edge only").
2. From T0 − 60 min, opens the System Check and completes steps 1–9, then the consent and baseline steps. The attempt becomes READY.
3. At T0, reads instructions, enters the access code if required, and clicks Start. Fullscreen is enforced and the attempt becomes IN_PROGRESS. The watermark is visible and the timer shows server-derived time remaining.
4. Answers questions. The sync indicator shows "All saved." Moves between sections and confirms the "section will be locked" prompt.
5. Submits with confirmation. The receipt screen shows the receipt ID, and media stops.
6. After release, views results per resultVisibility.

### 6.2 Candidate — disruptions
- Wi-Fi drops for 3 min: the UI shows "Offline — 4 pending" and the candidate keeps answering. On reconnect the buffer flushes, and HEARTBEAT_LOST is raised (reviewer sees the network context).
- Browser crashes: the candidate reopens and logs in. The session lock is still held (< 60 s), so they see "Resuming…". Once the lock expires or heartbeat-based takeover applies, they re-acquire media (short re-check of steps 4–6 and 9). Answers rehydrate from the server plus IndexedDB. DEVICE_CHANGE is raised only if the takeover came from a different session.
- Screen share stopped accidentally: a blocking overlay with a "Share entire screen" button appears. The timer keeps running and SCREEN_SHARE_ENDED is raised.
- Deadline reached while offline: the server auto-submits with acknowledged answers. On reconnect the client sees the submitted state. Late buffered answers go to late_answer_submissions.

### 6.3 Examiner
1. Creates a bank, then authors questions (validated per type) and publishes them.
2. Builds a paper: sections, FIXED/POOL items, marks/negatives, shuffle. The pool sufficiency check passes.
3. Creates the exam: schedule, cohorts, capabilities preset, spotlight, result release, accommodations, proctors. Publishes it (SCHEDULED, paper frozen).
4. Monitors snapshot generation at T0 − 30 min.
5. After close: reviews the dashboard, works review cases (or delegates), regrades a faulty key if needed, releases results.

### 6.4 Proctor / Reviewer
- P1–P3: works the Human Review Queue. Claims a case, inspects the timeline and evidence, dismisses false positives, records an outcome or escalates INVALIDATED.
- P4: opens the Live Dashboard for an assigned exam, watches the grid, focuses on flagged candidates, warns/pauses/extends/terminates with reasons, and answers raised hands.

### 6.5 Admin
- Manages users/cohorts (CSV import), roles, and accommodations. Force-releases stuck session locks. Verifies the audit chain. Handles DPDP requests. Monitors system health during live windows.

---

## 7. State Machines

### 7.1 Attempt State

States: NOT_STARTED, READY, IN_PROGRESS, PAUSED_BY_PROCTOR, SUBMITTED, AUTO_SUBMITTED, TERMINATED, GRADING, GRADED.

| From | To | Trigger | Actor | Guards | Side effects |
|---|---|---|---|---|---|
| NOT_STARTED | READY | System check passed | Candidate | Within check window; consent recorded if required; baseline captured if WEBCAM_REQUIRED | Store check results; `checkValidUntil` |
| READY | IN_PROGRESS | Start | Candidate | ATT-1 guards | Set `startedAt`, compute deadline, acquire lock, deliver section 1 |
| IN_PROGRESS | PAUSED_BY_PROCTOR | Pause | Proctor/Admin | LIVE_PROCTORING enabled or Admin; reason | Record pauseStartedAt; hide content |
| PAUSED_BY_PROCTOR | IN_PROGRESS | Resume / auto-resume at maxPause | Proctor/Admin/System | — | Add paused duration; recompute deadline |
| IN_PROGRESS | SUBMITTED | Submit | Candidate | — | Release lock; stop media |
| IN_PROGRESS | AUTO_SUBMITTED | Deadline reached | System | now ≥ deadline | Release lock; notify client |
| IN_PROGRESS, PAUSED_BY_PROCTOR | TERMINATED | Terminate | Proctor/Admin | Reason mandatory; confirmation | Release lock; notify client; open review case |
| SUBMITTED, AUTO_SUBMITTED, TERMINATED | GRADING | Grading job | System | — | Run strategies |
| GRADING | GRADED | All items evaluated | System | — | Compute totals |
| GRADED | GRADING | Regrade | Examiner | Grading override exists | Score history entry |

Rules:
- Any transition not in the table is rejected (409 Conflict) and audited.
- All transitions use optimistic locking. On a version conflict (e.g., proctor Pause racing candidate Submit), the first committed transition wins and the loser receives 409 with the current state. The client then refreshes and shows the actual state.
- A paused attempt that reaches its frozen deadline cannot happen (the timer is frozen). Hard close is extended by paused time per ATT-2.
- "Absent" is derived (NOT_STARTED/READY at entryClosesAt), not a state.
- Terminal states for the candidate: SUBMITTED, AUTO_SUBMITTED, TERMINATED, GRADING, GRADED. No answers are accepted after these.

### 7.2 Exam State

DRAFT → SCHEDULED → OPEN → CLOSED → RESULTS_RELEASED → ARCHIVED; DRAFT/SCHEDULED → CANCELLED; SCHEDULED → DRAFT (only before snapshot generation starts).

- SCHEDULED → OPEN at entryOpensAt (system).
- OPEN → CLOSED when RES-5 holds.
- CLOSED → RESULTS_RELEASED per RES-1. Partial withholding is per attempt.
- RESULTS_RELEASED → ARCHIVED manually by the examiner, or automatically after 365 days. Archived exams are read-only.
- Exam state and attempt state are independent aggregates. Exam state transitions don't directly mutate attempts; system jobs act on attempts using exam times.

### 7.3 Review Case State
OPEN → IN_REVIEW → RESOLVED; IN_REVIEW → OPEN (release/timeout); RESOLVED → IN_REVIEW (Admin reopen with reason).

---

## 8. Failure Modes & Edge Cases

| # | Scenario | Required behavior |
|---|---|---|
| F1 | 300 candidates click Start within 60 s | Snapshots pre-generated and cached; start is a lock + state write + section fetch; p95 ≤ 2 s (NFR-2) |
| F2 | Pool has fewer matching questions than N at snapshot time | Impossible after publish (paper frozen, versions immutable, sufficiency validated at publish); snapshot job asserts and fails loudly if violated |
| F3 | Question edited after exam scheduled | New version created; exam keeps pinned version; examiner shown "newer version exists" (informational) |
| F4 | Answer key wrong, discovered post-exam | Regrade via exam-scoped override (GRD-6) |
| F5 | Two tabs/devices open same attempt | Second blocked by session lock (AUTH-6) |
| F6 | Candidate's clock is wrong by hours | Irrelevant: server deadline; display uses measured offset |
| F7 | App server restarts mid-exam | Clients reconnect; state from DB; acked answers safe; scheduler resumes auto-submits (catches overdue attempts on startup); outbox relays unsent events |
| F8 | Redis unavailable | Snapshot reads fall back to PostgreSQL; session lock falls back to DB row lock with heartbeat column (degraded, alert raised); rate limits fail-open for answer saves, fail-closed for Run/Submit |
| F9 | Judge0 down during exam | Runs disabled with message; Submits queued; grading waits (COD-8) |
| F10 | MinIO down | Evidence uploads dropped after retries; flags persist with "evidence missing" |
| F11 | LiveKit down | Exam continues; live grid shows disconnected tiles; AI and lockdown unaffected |
| F12 | Candidate revokes camera mid-exam | Blocking overlay; CAMERA_ENDED; timer continues |
| F13 | macOS Screen Recording permission not granted | System Check step 6 fails with OS-specific guidance; cannot reach READY |
| F14 | Candidate connects external display mid-exam | LCK-5 overlay + flag |
| F15 | Proctor pauses and disconnects | Auto-resume after maxPauseMinutes (LIV-4) |
| F16 | Proctor Pause and candidate Submit race | Optimistic lock; first commit wins; other gets 409 (7.1) |
| F17 | Save arrives after deadline | Grace 5 s, else late_answer_submissions (SAV-5) |
| F18 | Section timer expires while candidate typing FIB | Last debounced save within grace accepted; section locks; client advances |
| F19 | Malicious regex in FIB authoring | Rejected by validator; runtime 50 ms cap (QB-3, GRD-2) |
| F20 | Candidate tampers client to send forged answers for items not in snapshot | Rejected (SAV-4); audited |
| F21 | Candidate replays/edits telemetry to suppress flags | Heartbeat absence and TRACKER_SILENT detect silence; suppression itself not fully preventable (Section 12) |
| F22 | Candidate added to cohort after T0 − 30 | On-demand snapshot at READY (EXM-6) |
| F23 | Exam cancelled while attempts in progress | Not allowed: cancel only from DRAFT/SCHEDULED; for OPEN exams, admin terminates attempts individually with reason |
| F24 | Accommodation granted mid-exam | Deadline recomputed; client resyncs within 60 s (ACC-4) |
| F25 | Browser auto-updates/restarts mid-exam | Treated as crash (6.2) |
| F26 | Candidate declines DPDP consent | Cannot take proctored exam; owner contact shown; no attempt data beyond consent decision stored |
| F27 | Evidence purge while case open | Purge deferred until case resolved (PRV-2) |
| F28 | JPlag finds similarity between candidate and starter code | Excluded via base template (SIM-1) |
| F29 | Negative total score | Displayed as-is unless floor enabled (GRD-3) |
| F30 | Large paste of candidate's own earlier code from same editor | Internal buffer → not flagged (TEL-2) |

---

## 9. Non-Functional Requirements

- **NFR-1 Capacity**: 300 concurrent IN_PROGRESS attempts per exam window on the reference deployment: 2 stateless application instances (4 vCPU / 8 GB each; one alone must sustain the load so rolling restarts are safe), plus PostgreSQL, Redis, single-broker Kafka and MinIO. A node loss must not lose acknowledged answers or require candidates to re-login. P4 SFU sized separately (≈ 250 Mbps ingress at 300 candidates).
- **NFR-2 Latency (p95, at 300 concurrent)**: answer save ack ≤ 300 ms; start exam ≤ 2 s; section fetch ≤ 800 ms; proctor action reflected on client ≤ 2 s; flag visible in review/live dashboard ≤ 5 s.
- **NFR-3 Durability**: an acknowledged answer is never lost (ack after commit). RPO for acknowledged data = 0 within the database's durability guarantees.
- **NFR-4 Timer accuracy**: auto-submit within 5 s of the deadline; client display drift ≤ 1 s.
- **NFR-5 Availability**: no planned downtime during exam windows. The app restarts and recovers per F7 with ≤ 60 s client-visible disruption.
- **NFR-6 Security**:
  - OWASP ASVS Level 2 targets for auth, session, access control, input validation.
  - Rate limits on auth, saves (per attempt ≤ 10/s), Run/Submit, presign requests, access codes.
  - Strict Content Security Policy.
  - Sanitized rich text.
  - No secrets in the client.
  - All traffic over TLS.
- **NFR-7 Privacy**: DPDP-aligned consent, purpose limitation, retention, rights (Section 5.14). Personal data minimized in logs (no answers or images in application logs).
- **NFR-8 Accessibility**: WCAG 2.1 AA for all non-exam screens and for exam screens in accessibilityMode (spotlight off, keyboard operability, contrast, focus).
- **NFR-9 Browser support**: desktop Chrome and Edge, last 2 major versions, Windows 10+/macOS 12+/Ubuntu 22.04+. All other browsers are blocked at the System Check with guidance.
- **NFR-10 Client performance**: on a 4-core/8 GB laptop with integrated graphics, MediaPipe (P2) uses ≤ 25% CPU at ≥ 5 fps processing (adaptive frame rate). The exam UI stays responsive (input latency ≤ 100 ms).
- **NFR-11 Observability**: structured logs with correlation IDs (requestId, attemptId). Metrics: active attempts, save rate/latency/errors, WebSocket sessions, queue depth (Judge0, outbox), snapshot job progress, flag rate per code. Health endpoints. An exam-day dashboard.
- **NFR-12 Testability**: domain logic (state transitions, grading strategies, deadline calculation, risk scoring) is pure and unit-tested without Spring. Integration tests against real PostgreSQL/Redis (containers). Load test script for F1 and steady-state autosave at 300 users is part of P1 acceptance.

---

## 10. Acceptance Criteria

### P1 — Core Exam Engine
1. Given a published exam with a 3-section paper containing POOL items, when snapshot generation runs, then every eligible candidate has exactly one snapshot with no duplicate questions, pinned versions, and a recorded seed, and re-running creates no duplicates.
2. Given two candidates in the same exam, their item order and option order differ when shuffle is enabled, and are identical across reloads for the same candidate.
3. Given a candidate offline for 2 minutes while answering 5 items, when connectivity returns, then all 5 answers are acknowledged, and the server holds the highest-clientSeq value for each.
4. Given the deadline passes while a candidate is disconnected, then within 5 s the attempt is AUTO_SUBMITTED with acknowledged answers, and later saves land in late_answer_submissions with LATE_SYNC_REJECTED.
5. Given an attempt open in browser A, when the candidate opens it in browser B, then B is blocked. After A has been silent > 60 s, B can take over and DEVICE_CHANGE is recorded.
6. Given `screen.isExtended === true`, the System Check fails step 4 and Start is impossible.
7. Given a non-"monitor" display surface is shared, step 6 fails.
8. Given LOCKDOWN, when the candidate exits fullscreen or switches tab for > 2 s, then a blocking overlay hides content, the timer continues, and the correct flag is stored with duration.
9. Given an accommodation of +25%, deadline and section durations scale by 1.25, and the spotlight is disabled when accessibilityMode is true.
10. Given MCQ_MULTI PARTIAL, FIB with regex blanks, and negative marks, grading results match a hand-computed fixture of at least 20 cases, including unanswered = 0.
11. Given a wrong answer key discovered after GRADED, when the examiner regrades, then all affected attempts are re-scored and score history shows old/new/reason/actor.
12. Given a concurrent Pause and Submit, exactly one transition commits and the other receives 409.
13. Given any STUDENT-facing API response, it contains no correctness fields, stable optionIds, or hidden tests (verified by contract tests).
14. Given 300 simulated candidates starting within 60 s and saving every 10 s, NFR-2 latencies hold for 30 minutes with zero lost acknowledged saves.
15. Audit chain verification passes on an untampered log and fails after a manual row modification.
16. The watermark shows name, ID, IP, and refreshing time on every exam screen. Removing it via DevTools raises WATERMARK_TAMPERED.
17. Killing the app between a state change and its event publish still delivers the event after restart (outbox), in per-attempt order, with no duplicate audit rows.
18. With 2 app instances, a proctor command issued on instance A reaches a candidate connected to instance B within 2 s. `ApplicationModules.verify()` passes in CI.

### P2 — AI Proctoring
1. With a single frontal face, a 30-minute session produces no FACE_MISSING/MULTIPLE_FACES flags. Looking down at the keyboard for < 5 s produces no HEAD_POSE_DEVIATION.
2. Leaving the frame for ≥ 5 s yields exactly one FACE_MISSING (debounced) with a webcam evidence image in object storage.
3. A second person in frame for ≥ 3 s yields MULTIPLE_FACES, and the attempt is queued as HIGH.
4. Stopping the MediaPipe loop (e.g., via DevTools) while keeping the page alive yields TRACKER_SILENT within 45 s.
5. Evidence uploads never pass through the app server. Upload policies reject oversize and wrong content type and expire after 60 s. Only HEAD-verified objects are registered.
6. With MinIO stopped, flags persist with "evidence missing," and the exam is unaffected.
7. The purge job deletes evidence older than retention after release, skips open cases, and records a purge audit entry.
8. The erasure request anonymizes the profile and deletes evidence, or is deferred with a visible reason when a case is open.
9. A reviewer can dismiss a flag with a reason. The risk band recomputes, and the audit entry exists.

### P3 — Coding
1. Run executes sample tests only and enforces 1/10 s and 40/question limits with clear UI feedback.
2. Submit evaluates hidden tests through the queue. Hidden inputs/outputs never reach the client.
3. Final evaluation scores the latest saved code even if it was never submitted.
4. Infinite loops and memory bombs are terminated within configured limits. Sandbox code has no network access.
5. With Judge0 stopped, Runs fail gracefully, Submits queue and complete after recovery, and attempts remain GRADING until then.
6. An external paste of ≥ 80 chars raises LARGE_EXTERNAL_PASTE. Internal copy-paste does not.
7. Replay reconstructs the final source exactly from snapshots + change events.
8. JPlag flags a planted near-duplicate pair at ≥ 70% and ignores starter code.

### P4 — Live Proctoring
1. A proctor grid of 30 candidates stays smooth (low layers only) on a standard laptop. Focus switches to high layers within 2 s.
2. Warn/Pause/Resume/Extend/Terminate are reflected on the candidate within 2 s, are audited, and Pause freezes the server deadline.
3. A pause exceeding maxPauseMinutes auto-resumes and alerts the proctor.
4. An SFU outage doesn't interrupt the exam. Tiles show disconnected and recover on SFU return.
5. Stopping screen share is visible on the proctor tile and raises SCREEN_SHARE_ENDED.

---

## 11. Success Metrics (Showcase + Product)

- Zero acknowledged-answer loss across all load and chaos tests.
- False-positive rate for P2 AI flags: < 1 MEDIUM+ AI flag per compliant candidate per hour (measured in a pilot of ≥ 20 sessions).
- Every review outcome traceable via audit chain to evidence and actor.
- Domain core test coverage ≥ 85% (state machine, grading, deadline, risk scoring).
- Each design pattern in ARCHITECTURE.md maps to at least one requirement ID in this PRD.

---

## 12. Known Limitations & Accepted Risks

- Everything client-side can be read, modified, or silenced by a determined user with DevTools or a modified browser: the spotlight, watermark, lockdown, and AI tracker. Mitigation is detection of absence (heartbeats, TRACKER_SILENT), server-side authority over answers/time/keys, and human review.
- Mirrored displays, a second device (phone/laptop) out of camera view, and content-protected overlay apps hidden from screen capture cannot be reliably detected. The secondary camera that would mitigate some of this is excluded by decision. Residual mitigation: randomization, watermark traceability, coding telemetry/replay, similarity analysis.
- Virtual webcams are not reliably detectable. Accepted.
- Head-pose flags will still produce false positives (note-taking, rough work). They are low weight and reviewed by humans.
- Network-induced flags (HEARTBEAT_LOST) are ambiguous by nature. Reviewers see network context.
- Browser vendors may change permission/API behavior (getDisplayMedia, Window Management). The System Check is the single place to adapt.

---

## 13. Assumptions

- Candidates use personal or lab laptops with a built-in or USB webcam and admin rights sufficient to grant browser/OS permissions.
- One exam window has ≤ 300 concurrent candidates. Larger drives are run as multiple windows.
- Institution-provided candidate identities (externalId) are trusted. No in-platform ID-document verification in v1. Baseline face capture supports human comparison during review.
- Deployment is single-region (India). Times are stored in UTC and displayed in IST by default.
