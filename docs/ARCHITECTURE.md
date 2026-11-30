# ARCHITECTURE — Online Examination & Proctoring Platform

Status: Locked for implementation (v1.0). Companion to PRD.md (requirement IDs referenced as `PRD:XXX-n`).
Stack: Java 21+, Spring Boot 4.1+/4.2+ (Spring Framework 7, Hibernate ORM 7.x, Jackson 3), Spring Modulith 2.x, Spring Security, Spring Data JPA, Spring Kafka, Spring WebSocket (STOMP), PostgreSQL 16+, Redis 7+, Apache Kafka 4.x (KRaft), MinIO, LiveKit, Judge0 ≥ 1.13.1, React + TypeScript + Tailwind, Monaco, @mediapipe/tasks-vision.

---

## 0. Architecture Decisions & Refinements to the Mandate

Each decision below refines the mandate. They are binding.

| # | Decision | Why |
|---|---|---|
| AD-1 | Kafka is kept, but sized honestly. At 300 candidates, peak integration traffic is ~150–250 events/s, which a single broker handles easily. Kafka earns its place through durable replay, per-attempt ordering, consumer-group fan-out and backpressure for code execution, not through throughput. Dev uses a single KRaft node; production uses 3. | Avoids pretending Kafka is needed for scale; justifies it on semantics. |
| AD-2 | **Single active outbox relay** (leader-elected via ShedLock on Redis, lock TTL 10 s). The relay is woken by PostgreSQL `LISTEN/NOTIFY` with a 500 ms fallback poll. Uses an idempotent Kafka producer (`enable.idempotence=true`, `acks=all`). | Several concurrent relays using `SKIP LOCKED` can publish two events of the same attempt out of order. One relay keeps per-key order and is far below its throughput limit. |
| AD-3 | Run and Submit are split into separate topics. `code.run.requested` is produced directly (no outbox): Runs are ephemeral, live 1 h, and a lost Run is simply retried by the candidate. `code.submission.requested` goes through the outbox, with non-blocking retry topics and the DLT `code.submission.dlq`. | Kafka has no priority. A shared topic lets deadline Run-spam delay scored Submits (head-of-line blocking). Runs also need low latency, and an outbox poll adds latency. |
| AD-4 | A **global Redis lease-semaphore** (`judge0:leases`) caps in-flight Judge0 batches, independent of partition count or app replica count. Consumers pause their partitions when no permit is available. | Partitions × consumer concurrency is not Judge0 capacity. Adding app replicas must never overload the sandbox pool. |
| AD-5 | `Exam` (scheduling, eligibility, capabilities) lives in **delivery**, not assessment. Assessment owns content and grading rules: banks, questions, papers, answer keys, hidden tests, grading strategies, regrade overrides. | Removes the cycle assessment ↔ delivery. Answer keys never leave the assessment module (grading is a facade call that returns only scores). |
| AD-6 | Add a `shared` **OPEN** module holding integration-event contracts, the outbox writer/relay, Kafka/Redis/S3 infrastructure, security and web primitives. Modules depend on event contracts in `shared`, not on each other's event types. | Without this, consuming another module's event type creates a module dependency and cycles (Modulith treats event types as dependencies). |
| AD-7 | **One PostgreSQL schema per module** (`identity`, `assessment`, `delivery`, `proctoring`, `execution`, `audit`, `infra`). There are no cross-schema foreign keys; modules reference each other by UUID only. | Makes table ownership visible and enforceable in review. Allows later extraction of a module. |
| AD-8 | Proctor commands (pause, resume, extend, terminate, warn) are **REST with `Idempotency-Key`**. STOMP is used only to push notifications to clients. | Commands need HTTP semantics: 409 on optimistic-lock conflicts, idempotent retries, standard auth/CSRF and audit. Fire-and-forget STOMP frames don't provide these. Refines PRD:LIV-3 wording; the behavior is unchanged. |
| AD-9 | WebSocket scale-out uses **Redis Pub/Sub fan-out to per-node simple brokers**, not Spring's STOMP broker relay. | `StompBrokerRelay` needs a real STOMP broker (RabbitMQ/ActiveMQ), and Redis is not one. Fan-out is ~60 lines, adds no extra broker, and each node delivers only to its local sessions. |
| AD-10 | Two topics are added beyond the mandate: `exam.lifecycle` (OPENED, CLOSED, RESULTS_RELEASED, CANCELLED) and `proctoring.review.lifecycle`. JPlag is triggered by **exam CLOSED**, not by attempt events. Also added: `code.evaluation.completed`, `code.similarity.detected`, `identity.privacy.erasure`. | Similarity needs the whole cohort's final code, so it can't run per attempt. Delivery needs review holds for `AFTER_REVIEW` release without depending on proctoring. |
| AD-11 | `audit.trail.immutable` has **1 partition**, and a single `audit-writer` consumer extends the hash chain. | A global hash chain requires total order. Audit volume (~50/s peak) fits one partition comfortably. |
| AD-12 | Partitioned tables need the partition key in every unique constraint, so event-id uniqueness is enforced on the consumer side via `infra.processed_events (consumer_group, event_id)`, written in the same transaction as the consumer's effect. | PostgreSQL limitation on declarative partitioning. |
| AD-13 | MinIO lifecycle rules cannot express "N days after results release", so retention is two layers: (a) an app purge job enforces exact DPDP retention per exam prefix; (b) a bucket lifecycle expiration (200 days) is a hard backstop. Presigned URLs are signed with the **public** endpoint host. Uploads use **presigned POST policies** (MinIO Java SDK `PostPolicy`: `content-length-range`, `Content-Type`, exact key, 60 s), not presigned PUT. Downloads use presigned GET. | Presign signatures include the Host header. Signing with `minio:9000` and serving via `files.<domain>` fails signature validation. A presigned PUT cannot enforce a size cap server-side, but a POST policy can. The MinIO Java SDK is used for all object-storage calls (AD-19). |
| AD-14 | Pool candidates are **materialized at paper freeze** (`assessment.paper_pool_members`). Snapshot resolution samples from that frozen set, seeded per attempt. | Otherwise a question version published after the exam was scheduled could appear in snapshots, which violates the paper freeze (PRD:EXM-4). |
| AD-15 | Spring Boot 4 brings **Hibernate 7 and Jackson 3**. `@JdbcTypeCode(SqlTypes.JSON)` mapping is unchanged. Hibernate's JSON `FormatMapper` is configured to use the Spring-managed `JsonMapper` so polymorphic payloads round-trip with one configuration. If the pinned Hibernate version lacks native Jackson 3 support, a custom `FormatMapper` adapter is registered. | Avoids silent double-configuration of Jackson. |
| AD-16 | Append-only, high-volume tables (`outbox_events`, `audit_logs`, `answer_revisions`, `code_telemetry_batches`) are written with `JdbcClient`, not JPA. | No ORM value for insert-only rows. Avoids composite-key entity mapping for partitioned tables. |
| AD-17 | Diagrams: topology and module maps in **Mermaid** (renders natively on GitHub); class and sequence diagrams in **PlantUML** as mandated. CI renders the PlantUML to SVG under `docs/diagrams/`. | GitHub does not render PlantUML inline. |
| AD-18 | Spring Modulith is used for **structure verification, documentation and `@ApplicationModuleTest`**. Its event-publication registry is **not** used for integration events: there is exactly one outbox, owned by `shared.outbox`. | Two outbox mechanisms would split delivery guarantees and confuse ops. |
| AD-19 | The **MinIO Java SDK is the only object-storage client** (presigned POST policies, presigned GET, HEAD, prefix delete); AWS SDK v2 is not used. MinIO stopped publishing community images and archived its repository (2025), so `minio` and `mc` are **built from pinned source tags** (`deploy/minio/Dockerfile`: `RELEASE.2025-10-15T17-29-55Z` / `RELEASE.2025-08-13T08-35-41Z`). The same image serves compose and the Testcontainers suite. | One S3 client instead of two; reproducible dev/test infrastructure without depending on unpublished upstream images. Revisit (S3-compatible replacement) before production. |
| AD-20 | POOL slots are filled by **bipartite matching** (Kuhn augmenting paths) over each pool's candidates in seeded-shuffle order, keyed by question **lineage**, with FIXED lineages excluded. The same check decides pool sufficiency at save and freeze. A paper gives at most 500 questions per attempt. | Greedy sampling can fail on overlapping pools even when a repeat-free assignment exists (PRD SNP-1, F2). Matching is exact, deterministic for a seed, and still random-looking. |
| AD-21 | **Proctoring capabilities are enabled by an allow-list** (`app.platform.enabled-capabilities`, default LOCKDOWN, SCREEN_SHARE_REQUIRED, WEBCAM_REQUIRED, LIVE_PROCTORING) instead of a single platform phase. The agreed delivery path ships live proctoring (P4) before AI proctoring (P2), which a phase ordering cannot express; exams asking for a capability that is not enabled are rejected with `"X is not enabled on this platform"`. The flag catalog keeps its own phase tag (`app.platform.phase`) for client-reportable codes. |
| AD-22 | **"Capture now" is taken from the proctor's live view** (approved with live proctoring 2). The proctor's browser grabs the current webcam and screen frames it already receives (high simulcast layer), uploads them with presigned POST policies straight to MinIO (`evidence/{examId}/{attemptId}/capture-{id}-{webcam|screen}.jpg`, JPEG ≤ 500 KB, 60 s), then registers the keys; the server HEADs each object before inserting `MANUAL_CAPTURE` evidence. Instant, independent of the candidate's browser (which cannot interfere), and evidence still never transits the app server (EVD-1). Resolution is capped by the live layer (~480p webcam, ≤1080p screen). |
| AD-23 | **DPDP requests are orchestrated by proctoring** (approved with the privacy milestone). Identity owns `privacy_requests` and the SLA but may not call delivery or proctoring (cycle). It publishes `PrivacyRequestEvent` REQUESTED on `identity.privacy.erasure` (exports too); one consumer, `proctoring-erasure`, which may read delivery and identity, defers an erasure while any result is unsettled (unreleased, under review) or a review case is open, otherwise deletes every `evidence/{examId}/{attemptId}/` prefix of the user and redacts their raised-hand texts, or builds the export JSON into the reports bucket; it reports DEFERRED or COMPLETED on the same topic. `identity-erasure-tracker` stores the outcome and, for a completed erasure, anonymizes the user in the same transaction. Deferred requests are re-published hourly. No delivery or execution consumer is needed until those modules hold erasable personal data beyond evidence. |
| AD-24 | **Production runs on one self-hosted Linux VM** (approved in production readiness): the compose topology plus `deploy/compose.prod.yml` (restart policies, rotated logs, PostgreSQL tuning, no Kafka host listener), with PITR from PostgreSQL's own WAL archive plus nightly `pg_basebackup` into a separate backup disk, a nightly MinIO mirror, and an optional off-site hook (`deploy/scripts/backup.sh`, `pg-restore.sh`, `docs/RUNBOOK.md`). This supersedes the "production deltas" (managed PostgreSQL, 3 Kafka brokers, 4-node MinIO) for this deployment. Two app replicas still survive each other (F7), but the VM is a single point of failure, with recovery by restore onto a new VM. Kafka stays single-broker, and the outbox covers its loss. | One operator for one institution: the least moving parts that still give point-in-time recovery and zero-downtime app upgrades. The documented limits keep the trade-off honest. |
| AD-27 | **Banks and papers can be archived (`archived_at`) and deleted only while unused** (PRD QB-8, PAP-5, agreed 2026-11-30). V15 narrows the invariant-5 trigger instead of removing it: UPDATE rules are unchanged, and DELETE of a published or archived question version is allowed only when no paper item, frozen pool member or grading override refers to it. Snapshots only pin versions from frozen papers, so nothing an exam used can be deleted. Paper deletion is limited to DRAFT papers; because assessment cannot see delivery's exams (no module cycle), the UI checks for draft exams still pointing at the paper. `load-tests/cleanup.sql` removes load-test data locally and leaves the append-only audit log untouched. | Lets examiners tidy their workspace without weakening the immutability of anything a result depends on. |
| AD-26 | **Google sign-in is a hand-rolled OIDC authorization-code flow with PKCE** (PRD AUTH-9, agreed 2026-11-29): `GoogleOAuth` builds the consent URL, exchanges the code over `RestClient` and verifies the ID token with the already-present `spring-security-oauth2-jose` (`NimbusJwtDecoder` on Google's JWKS; issuer, audience, expiry, nonce, `email_verified`). State, verifier, nonce and the return path live in a 10-minute `HttpOnly; Secure; SameSite=Lax` cookie scoped to `/api/auth/google` (Lax because Google's redirect back is cross-site); the session cookies stay `Strict`. No `spring-boot-starter-oauth2-client` and no Google script on our pages, so the stateless security chain and the `'self'` CSP are unchanged. Credentials: `GOOGLE_CLIENT_ID` / `GOOGLE_CLIENT_SECRET`; empty disables the feature. | Smallest change to a hardened, stateless cookie-JWT setup; nothing third-party runs inside exam pages. |
| AD-25 | **Observability is Prometheus + Alertmanager + Grafana + Loki + Tempo + Alloy** (profile `observability`), with tracing through Spring Boot's OpenTelemetry starter (approved in production readiness). Traces cross the outbox: `OutboxWriter` stamps the current span's W3C `traceparent` (sampled or not) into the envelope and record headers, and Kafka listener observation continues it. The OTLP exporter is switched separately from propagation, which Boot ties to `management.tracing.export.enabled`. Grafana is reachable only through Caddy with its own login; nothing else publishes a port. | One request can be followed from HTTP through every consumer effect (§7.4), and the exam-day dashboard and alerts cover NFR-11 without a SaaS dependency. |

---

## 1. System & Infrastructure Topology

### 1.1 Topology diagram

```mermaid
flowchart LR
  subgraph Client["Candidate / Examiner / Proctor (Desktop Chrome / Edge)"]
    SPA["React SPA<br/>Monaco · MediaPipe (Web Worker)<br/>IndexedDB answer buffer"]
  end

  subgraph Public["network: public"]
    PROXY["Reverse proxy (Caddy)<br/>TLS · /api · /ws upgrade · SPA<br/>files.* → MinIO · live.* → LiveKit"]
    LK["LiveKit SFU<br/>UDP 50000-60000 · TCP 7881"]
  end

  subgraph Backend["network: backend (internal: no internet)"]
    APP1["Spring Boot Modular Monolith #1"]
    APP2["Spring Boot Modular Monolith #2..n"]
    PG[("PostgreSQL 16+<br/>schema per module")]
    RD[("Redis 7+<br/>cache · locks · rate limits · pub/sub")]
    KF[("Kafka 4.x KRaft")]
    MINIO[("MinIO<br/>evidence · reports")]
  end

  subgraph Sandbox["network: judge0 (internal: no internet)"]
    J0API["Judge0 API 1.13.1+"]
    J0W["Judge0 workers (privileged, isolate)"]
    J0DB[("Judge0 Postgres")]
    J0RD[("Judge0 Redis")]
  end

  SPA -- HTTPS / WSS --> PROXY
  SPA -- presigned POST/GET --> PROXY
  SPA -- WebRTC media --> LK
  PROXY --> APP1 & APP2
  PROXY -- files.* --> MINIO
  PROXY -- live.* signaling --> LK
  APP1 & APP2 --> PG & RD & KF & MINIO
  APP1 & APP2 -- REST + X-Auth-Token --> J0API
  APP1 & APP2 -- token mint / RoomService --> LK
  LK -- webhooks --> APP1 & APP2
  J0API --> J0DB & J0RD
  J0W --> J0DB & J0RD
```

### 1.2 Component responsibilities

| Component | Role | Scale unit (300 concurrent) | State |
|---|---|---|---|
| Reverse proxy | TLS termination, routing, WebSocket upgrade, static SPA, Host-preserving proxy to MinIO/LiveKit | 1 | Stateless |
| App instances | All modules; REST, STOMP, Kafka consumers, schedulers | 2 (4 vCPU / 8 GB each); 1 suffices, 2 for rolling restarts | Stateless (sessions in cookies; WS connections node-local) |
| PostgreSQL | Source of truth for all domain data, outbox, audit | 1 primary (+ optional streaming replica for reports) | Durable |
| Redis | Snapshot/question cache, session locks, heartbeats ZSETs, rate limits, Judge0 semaphore, ShedLock, WS fan-out | 1 (AOF on) | Rebuildable except in-flight locks |
| Kafka | Integration events, work queues for code execution | 1 (dev) / 3 (prod), RF 3 in prod | Durable (retention per topic) |
| MinIO | Evidence images, baseline photos, JPlag reports | 1 (dev) / 4-node erasure set (prod) | Durable, lifecycle-managed |
| LiveKit | SFU for webcam + screen (P4) | 1 node ≈ 250 Mbps ingress at 300 publishers | Ephemeral |
| Judge0 | Sandboxed execution (P3) | API ×1, workers sized to semaphore (default 8 concurrent batches) | Ephemeral; its own DB/Redis |

### 1.3 Trust boundaries
1. **Browser ↔ proxy.** Everything the client sends is untrusted. Server authority covers time, answers, keys, state and grading.
2. **Browser ↔ MinIO.** Direct transfer through the proxy, using presigned single-object URLs only. The browser holds no credentials.
3. **App ↔ Judge0.** Judge0 is reachable only on the `judge0` network with an auth token. Candidate code runs inside isolate with networking disabled, and the containers have no internet route.
4. **App ↔ LiveKit.** Server-minted JWTs scoped to a room and role. Webhooks are signature-verified.

---

## 2. Modular Monolith Structure & Dependency Rules

### 2.1 Modules

| Module | Owns (schema) | Responsibilities | Exposed API (named interface) |
|---|---|---|---|
| `shared` (OPEN) | `infra` | Event contracts, outbox writer + relay, Kafka/Redis/S3 infra, WS fan-out, rate limiting, security (JWT cookie filter, `CurrentUser`), problem+json errors, idempotency keys, clock | All public types |
| `identity` | `identity` | Users, roles, cohorts, auth, tokens, invites, profile accommodations defaults, DPDP requests | `identity::api` → `IdentityFacade`, `CohortFacade`, DTOs |
| `assessment` | `assessment` | Banks, questions (versioned, polymorphic), hidden tests, validators, papers/sections/items, pool freeze, grading strategies, regrade overrides | `assessment::api` → `PaperFacade`, `QuestionContentFacade`, `GradingFacade`; `assessment::execution` → `CodeSpecFacade` |
| `delivery` | `delivery` | Exams (schedule, eligibility, capabilities, accommodations), snapshots, system check, consent, attempts + state machine, timers, answers/autosave, grading orchestration, results, release | `delivery::api` → `AttemptQueryFacade`, `AttemptCommandFacade`, `ExamQueryFacade` |
| `proctoring` | `proctoring` | Telemetry ingestion, risk flags, evidence registry, risk scoring, review queue, live dashboard, LiveKit tokens/webhooks, proctor messaging | `proctoring::api` → `ProctoringQueryFacade` (used only by admin reports) |
| `execution` | `execution` | Run/Submit APIs, Judge0 client, run/submission workers, final evaluation, editor telemetry + replay, JPlag runs | none (no inbound sync deps) |
| `audit` | `audit` | Audit writer (hash chain), query, chain verification, partition archival | none |

### 2.2 Module dependency diagram (sync only; arrows = "may call facade of")

```mermaid
flowchart TB
  shared["shared (OPEN)"]
  identity --> shared
  assessment --> shared
  delivery --> identity
  delivery --> assessment
  delivery --> shared
  proctoring --> delivery
  proctoring --> identity
  proctoring --> shared
  execution --> delivery
  execution -->|"assessment::execution only"| assessment
  execution --> shared
  audit --> shared
```

The graph is acyclic and verified by `ApplicationModules.verify()`. Async edges (Kafka) don't create compile-time dependencies because contracts live in `shared.events`.

### 2.3 Package tree

```
com.examplatform
├── ExamPlatformApplication.java
├── shared/                                   @ApplicationModule(type = OPEN)
│   ├── events/                               integration contracts (records only)
│   │   ├── EventEnvelope.java                eventId, type, version, occurredAt, aggregateId, traceparent, payload
│   │   ├── Topics.java                       topic name constants
│   │   ├── attempt/AttemptLifecycleEvent.java  (record + Kind: STARTED, PAUSED, RESUMED, EXTENDED, SUBMITTED, AUTO_SUBMITTED, TERMINATED, GRADING_STARTED, GRADED)
│   │   ├── exam/ExamLifecycleEvent.java
│   │   ├── proctoring/FlagRaised.java, ReviewCaseEvent.java
│   │   ├── code/RunRequested.java, SubmissionRequested.java, EvaluationCompleted.java, SimilarityDetected.java
│   │   ├── audit/AuditEvent.java
│   │   └── privacy/ErasureEvent.java
│   ├── outbox/       OutboxWriter.java (public), OutboxRelay.java, OutboxRow.java, ProcessedEventGuard.java
│   ├── messaging/    KafkaConfig.java, KafkaTopicsConfig.java (NewTopic beans), WsFanout.java, WsFanoutListener.java
│   ├── storage/      ObjectStorage.java (presignPostPolicy/presignGet/head/deletePrefix), S3Config.java
│   ├── ratelimit/    RateLimiter.java, RateLimitPolicy.java (Bucket4j + Lettuce)
│   ├── coordination/ LeaseSemaphore.java (Lua), SessionLock.java (Lua), ShedLockConfig.java
│   ├── security/     CookieJwtAuthFilter.java, JwtService.java, CurrentUser.java, Role.java, StompAuthInterceptor.java, CsrfConfig.java
│   ├── web/          ProblemDetails advice, IdempotencyKeyFilter.java, PageDto.java
│   ├── time/         ClockProvider.java
│   └── ids/          UuidV7.java
├── identity/
│   ├── api/          @NamedInterface("api")  IdentityFacade, CohortFacade, UserSummary, AccommodationDefaults
│   ├── domain/       User, Cohort, RefreshToken, ActionToken, PrivacyRequest, PasswordPolicy
│   ├── persistence/  UserRepository, CohortRepository, ...
│   ├── application/  AuthService, UserAdminService, CsvImportService, PrivacyService
│   └── web/          AuthController, AdminUserController, CohortController, PrivacyController
├── assessment/
│   ├── api/          @NamedInterface("api")  PaperFacade, QuestionContentFacade, GradingFacade,
│   │                 ResolvedPaper, StudentQuestionView, Answer (sealed) + records, ItemScore, ScoringRuleDto
│   ├── execution/    @NamedInterface("execution")  CodeSpecFacade, CodeSpec, HiddenTestDto
│   ├── domain/question/   Question, QuestionPayload (sealed), McqPayload, TrueFalsePayload, FibPayload, CodePayload, ...
│   ├── domain/validation/ QuestionValidator<P>, McqValidator, TrueFalseValidator, FibValidator, CodeValidator, RegexSafetyChecker
│   ├── domain/paper/      ExamPaper, ExamSection, PaperItem, ItemSelection (sealed), PoolFreezer, PaperResolver
│   ├── domain/grading/    GradingStrategy<P,A>, GradingEngine, *GradingStrategy, TimeBoundedRegex, GradingOverride
│   ├── persistence/
│   ├── application/       QuestionService, PaperService, GradingService, RegradeOverrideService, BankImportService
│   └── web/               BankController, QuestionController, PaperController
├── delivery/
│   ├── api/          @NamedInterface("api")  AttemptQueryFacade, AttemptCommandFacade, ExamQueryFacade,
│   │                 AttemptContext, CodeItemContext, ExamProctoringConfig, ActorRef
│   ├── domain/exam/       Exam, ExamWindow, ExamStatus, CapabilitySet, ProctoringCapability, ProctoringPreset, Accommodation
│   ├── domain/attempt/    ExamAttempt, AttemptState, AttemptCommand, AttemptTransitions, DeadlinePolicy, PaperSnapshot, SystemCheck, Consent
│   ├── domain/answer/     AnswerRecord, AutosavePolicy, LateAnswer
│   ├── domain/result/     ItemScoreRecord, ScoreHistory, ReleasePolicy
│   ├── persistence/
│   ├── application/       ExamService, SnapshotService, SystemCheckService, AttemptService, AutosaveService,
│   │                      GradingOrchestrator, ResultService, AutoSubmitScheduler, SnapshotJob
│   ├── messaging/         CodeEvaluationListener, ReviewLifecycleListener, AttemptEventNotifier
│   └── web/               ExamController, CandidateExamController, SystemCheckController, AttemptController (incl. answers), AttemptHeartbeatController, ResultController, ProctorCommandController
├── proctoring/
│   ├── api/          @NamedInterface("api")  ProctoringQueryFacade
│   ├── domain/       RiskFlag, FlagCode, Severity, RiskScorer, AttemptRisk, ReviewCase, ReviewOutcome, EvidenceObject
│   ├── persistence/
│   ├── application/  TelemetryService, EvidenceService, ReviewService, LiveDashboardService, LiveKitTokenService, HeartbeatMonitor, RetentionPurgeJob
│   ├── messaging/    FlagIndexerListener, ProctorAlertListener, AttemptLifecycleListener, SimilarityListener, ErasureListener
│   └── web/          TelemetryController, EvidenceController, ReviewController, LiveController, LiveKitWebhookController (heartbeat STOMP handler lives in delivery.web, M5)
├── execution/
│   ├── domain/       CodeSubmission, SubmissionKind, SubmissionStatus, TelemetryBatch, SourceSnapshot, SimilarityRun
│   ├── judge0/       Judge0Client, Judge0BatchMapper, LanguageIdRegistry
│   ├── persistence/
│   ├── application/  RunService, SubmissionService, FinalEvaluationService, ReplayService, SimilarityService
│   ├── messaging/    RunWorker, SubmissionWorker, AttemptEndedListener, ExamClosedListener, VerdictNotifier
│   └── web/          CodeRunController, CodeSubmissionController, EditorTelemetryController, ReplayController
└── audit/
    ├── domain/       AuditEntry, HashChain
    ├── persistence/  AuditWriterDao (JdbcClient)
    ├── application/  AuditWriter, AuditQueryService, ChainVerifier, AuditPartitionArchiver
    ├── messaging/    AuditTrailListener
    └── web/          AuditController
```

Package-level declarations:

```java
// execution/package-info.java
@ApplicationModule(allowedDependencies = { "shared", "delivery::api", "assessment::execution" })
package com.examplatform.execution;

// proctoring/package-info.java
@ApplicationModule(allowedDependencies = { "shared", "delivery::api", "identity::api" })
package com.examplatform.proctoring;

// delivery/package-info.java
@ApplicationModule(allowedDependencies = { "shared", "identity::api", "assessment::api" })
package com.examplatform.delivery;

// assessment/package-info.java
@ApplicationModule(allowedDependencies = { "shared" })
package com.examplatform.assessment;

// assessment/api/package-info.java
@NamedInterface("api")
package com.examplatform.assessment.api;
```

### 2.4 Enforcement tests

```java
class ModularityTests {
  static final ApplicationModules modules = ApplicationModules.of(ExamPlatformApplication.class);

  @Test void modulesRespectBoundaries() { modules.verify(); }          // cycles, internal access, allowedDependencies

  @Test void writeDocumentation() {
    new Documenter(modules).writeModulesAsPlantUml().writeIndividualModulesAsPlantUml().writeModuleCanvases();
  }
}

// ArchUnit complements (inside ArchitectureRulesTest)
// 1. No class outside module X imports X.persistence.* or any @Entity of X.
// 2. Types in *.api packages must not reference *.domain or *.persistence types (DTOs only).
// 3. No @RestController returns a type from assessment.domain.* (answer-key leakage guard, PRD:QB-6).
// 4. Classes in shared.events (except the Topics constants holder) are records and depend only on java.* and shared.events.*.
// 5. Only shared.outbox may write to infra.outbox_events (checked via SQL string scan rule on JdbcClient usage).
```

Each module also gets an `@ApplicationModuleTest` slice that boots only that module plus `shared`, with mocks for the facades it depends on.

### 2.5 Interaction matrix

**Synchronous facade calls** (in-process, same transaction boundary rules: the caller never relies on the callee's transaction)

| Caller → Callee | Method | Purpose |
|---|---|---|
| delivery → identity | `CohortFacade.members(cohortIds)` | Materialize exam eligibility at publish |
| delivery → identity | `CohortFacade.existing(cohortIds)` | Reject unknown cohorts when an exam is configured (added M4) |
| delivery → identity | `IdentityFacade.summaries(userIds)`, `accommodationDefaults(userId)` | Display names, default accommodations |
| delivery → assessment | `PaperFacade.freeze(paperId)` / `validateForPublish(paperId)` | Freeze paper and materialize pools on exam publish |
| delivery → assessment | `PaperFacade.resolveForAttempt(paperId, seed)` → `ResolvedPaper` | Deterministic pool sampling per attempt |
| delivery → assessment | `QuestionContentFacade.studentViews(versionIds)` | Student-safe content (no keys) for cache |
| delivery → assessment | `GradingFacade.grade(questionVersionId, Answer, ScoringRuleDto, examId)` → `ItemScore` | Grading; keys never leave assessment |
| delivery → assessment | `GradingFacade.createOverride(examId, paperItemId, OverrideDto)` | Regrade (PRD:GRD-6) |
| proctoring → delivery | `AttemptQueryFacade.context(attemptId)` → `AttemptContext` | Ownership, state, examId, capabilities, baseline key |
| proctoring → delivery | `AttemptCommandFacade.pause/resume/extend/terminate(...)` | Proctor commands (AD-8) |
| proctoring → delivery | `ExamQueryFacade.isOwner(examId, userId)`, `isAssignedProctor(examId, proctorId, candidateId)`, `examsAccessibleTo(userId)`, `title(examId)`; `liveExams(userId, admin)`, `liveExam(examId)`, `roster(examId)`, `proctorCoverage(examId)` | Review authorization and queue scope (M8); live grid, room access and unattended detection (live proctoring 1) |
| delivery → assessment | `GradingFacade.releasedKeys(examId, keyRequests)` | RES-2 correct answers for a **released** FULL_REVIEW result only; stable option IDs are mapped to the candidate's opaque IDs by delivery (CLAUDE.md invariant 2 exception, added M8) |
| proctoring → identity | `IdentityFacade.summaries(userIds)` | Review/live tiles |
| identity → delivery (SPI) | `shared.attempts.RunningAttempts.forUser(userId)`, implemented by delivery | PRD AUTH-7: defer session revocation while an attempt runs (added M6). An SPI in `shared` keeps identity free of a dependency on delivery |
| execution → delivery | `AttemptQueryFacade.codeItemContext(attemptId, itemKey, userId)` → `CodeItemContext` | Validates ownership + IN_PROGRESS, returns questionVersionId |
| execution → delivery | `AttemptQueryFacade.latestCodeAnswers(attemptId)` | Final evaluation (PRD:COD-5) |
| execution → assessment | `CodeSpecFacade.spec(versionId)`, `hiddenTests(versionId)` | Limits, languages, tests |

**Asynchronous (Kafka)**

| Topic | Producer (module) | Consumer group → module | Effect |
|---|---|---|---|
| `exam.lifecycle` | delivery | `execution-similarity` → execution | On CLOSED, schedule JPlag per question/language |
| | | `proctoring-retention` → proctoring | On RESULTS_RELEASED, compute `purge_after` for evidence |
| `exam.attempt.lifecycle` | delivery | `delivery-grading` → delivery | On SUBMITTED/AUTO_SUBMITTED/TERMINATED, grade non-code items; mark code items pending |
| | | `execution-final-eval` → execution | Final evaluation of code items |
| | | `proctoring-live` → proctoring | Update live tiles, stop heartbeat tracking, open case on TERMINATED |
| | | `delivery-notifier` → delivery | Push PAUSED/RESUMED/EXTENDED/TERMINATED/AUTO_SUBMITTED to the candidate via WS fan-out |
| | | `identity-session-revoker` → identity | On SUBMITTED/AUTO_SUBMITTED/TERMINATED, revoke a deactivated user's deferred sessions once no attempt runs (AUTH-7) |
| `proctoring.telemetry.flagged` | proctoring | `proctoring-review-indexer` → proctoring | Risk aggregate, review case create/upgrade |
| | | `proctoring-alerts` → proctoring | Live alert via WS fan-out |
| `proctoring.review.lifecycle` | proctoring | `delivery-review-holds` → delivery | Maintain `review_hold`, `invalidated`; trigger AFTER_REVIEW release |
| `code.run.requested` | execution (direct) | `execution-run-workers` | Judge0 sample-test execution |
| `code.submission.requested` (+ retry topics, `code.submission.dlq`) | execution (outbox) | `execution-submit-workers` | Judge0 hidden-test execution |
| `code.evaluation.completed` | execution | `delivery-code-grading` → delivery | Grade code item; complete GRADING when all items scored |
| | | `execution-verdict-notifier` → execution | Push verdict to candidate |
| `code.similarity.detected` | execution | `proctoring-similarity` → proctoring | Raise CODE_SIMILARITY flags on both attempts |
| `audit.trail.immutable` | all (outbox) | `audit-writer` → audit | Append hash-chained audit rows |
| `identity.privacy.erasure` | identity, proctoring | `proctoring-erasure` → proctoring; `identity-erasure-tracker` → identity | AD-23: REQUESTED (identity) → DEFERRED or COMPLETED (proctoring); covers EXPORT and ERASURE |

---

## 3. OOAD Domain Model

### 3.1 Question model (assessment)

```plantuml
@startuml QuestionModel
skinparam classAttributeIconSize 0
package "assessment.domain.question" {
  enum QuestionType { MCQ_SINGLE\nMCQ_MULTI\nTRUE_FALSE\nFILL_BLANK\nCODE }
  enum QuestionStatus { DRAFT\nPUBLISHED\nARCHIVED }
  enum Difficulty { EASY\nMEDIUM\nHARD }

  class Question <<Entity, table=assessment.questions>> {
    - id : UUID
    - lineageId : UUID
    - versionNo : int
    - bankId : UUID
    - type : QuestionType
    - status : QuestionStatus
    - current : boolean
    - stem : String
    - difficulty : Difficulty
    - tags : Set<String>
    - defaultMarks : BigDecimal
    - payload : QuestionPayload  <<@JdbcTypeCode(SqlTypes.JSON)>>
    - rowVersion : long  <<@Version>>
    + editDraft(stem, tags, difficulty, payload) : void
    + publish(ValidatorRegistry) : void
    + nextDraftVersion() : Question
    + archive() : void
  }

  interface QuestionPayload <<sealed>> {
    + type() : QuestionType
  }
  class McqPayload <<record>> {
    mode : SelectionMode
    options : List<McqOption>
    + correctIds() : Set<String>
  }
  enum SelectionMode { SINGLE\nMULTI }
  class McqOption <<record>> { id : String\ntext : String\ncorrect : boolean }
  class TrueFalsePayload <<record>> { correct : boolean }
  class FibPayload <<record>> { blanks : List<FibBlank> }
  class FibBlank <<record>> { accepted : List<String>\nmode : MatchMode\ntrimWhitespace : boolean\ncollapseWhitespace : boolean }
  enum MatchMode { EXACT\nCASE_INSENSITIVE\nREGEX }
  class CodePayload <<record>> { languages : List<LanguageSpec>\nsamples : List<SampleTest>\nlimits : ExecutionLimits }
  class LanguageSpec <<record>> { language : Language\nstarterCode : String }
  enum Language { JAVA_21\nPYTHON_3\nCPP_17\nJAVASCRIPT_NODE }
  class SampleTest <<record>> { input : String\nexpectedOutput : String }
  class ExecutionLimits <<record>> { cpuMillis : int\nmemoryKb : int\nmaxSourceBytes : int }

  class HiddenTestCase <<Entity, table=assessment.hidden_test_cases>> {
    - id : UUID
    - questionId : UUID
    - ordinal : int
    - input : String
    - expectedOutput : String
    - weight : BigDecimal
  }

  interface "QuestionValidator<P extends QuestionPayload>" as QV {
    + payloadType() : Class<P>
    + validate(Question, P) : ValidationResult
  }
  class ValidatorRegistry { + validate(Question) : ValidationResult }
  class FibValidator
  class RegexSafetyChecker { + check(pattern) : ValidationResult }

  QuestionPayload <|.. McqPayload
  QuestionPayload <|.. TrueFalsePayload
  QuestionPayload <|.. FibPayload
  QuestionPayload <|.. CodePayload
  Question *-- QuestionPayload
  McqPayload *-- McqOption
  McqPayload --> SelectionMode
  FibPayload *-- FibBlank
  FibBlank --> MatchMode
  CodePayload *-- LanguageSpec
  CodePayload *-- SampleTest
  CodePayload *-- ExecutionLimits
  LanguageSpec --> Language
  Question "1" -- "0..*" HiddenTestCase : CODE only >
  QV <|.. FibValidator
  FibValidator --> RegexSafetyChecker
  ValidatorRegistry o-- QV
  Question ..> ValidatorRegistry : publish()
}
@enduml
```

Jackson mapping for the payload (Jackson 3; annotations package unchanged):

```java
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
  @JsonSubTypes.Type(value = McqPayload.class,       name = "MCQ"),
  @JsonSubTypes.Type(value = TrueFalsePayload.class, name = "TRUE_FALSE"),
  @JsonSubTypes.Type(value = FibPayload.class,       name = "FILL_BLANK"),
  @JsonSubTypes.Type(value = CodePayload.class,      name = "CODE")
})
public sealed interface QuestionPayload permits McqPayload, TrueFalsePayload, FibPayload, CodePayload {
  QuestionType type();
}

public record McqPayload(SelectionMode mode, List<McqOption> options) implements QuestionPayload {
  public McqPayload { options = List.copyOf(options); }
  public QuestionType type() { return mode == SelectionMode.SINGLE ? QuestionType.MCQ_SINGLE : QuestionType.MCQ_MULTI; }
  public Set<String> correctIds() { return options.stream().filter(McqOption::correct).map(McqOption::id).collect(toUnmodifiableSet()); }
}
```

`Question.type` is derived from `payload.type()` on every write. A DB CHECK constraint (Section 5) keeps the column and `payload->>'kind'` consistent.

Stems are Markdown, stored as text (at most 20 000 characters) and rendered by the client with raw HTML disabled, so no HTML reaches the DOM. CSP is the second line of defense; there is no server-side HTML sanitizer. MCQ option IDs are assigned by the server when omitted and kept across versions. Examiner-facing DTOs (`assessment.application.PayloadDto`) mirror the payload so controllers never touch `assessment.domain` (Section 2.4, rule 3).

### 3.2 Grading (assessment) — Strategy + Java 21 record patterns

```plantuml
@startuml Grading
skinparam classAttributeIconSize 0
package "assessment.api" {
  interface Answer <<sealed>>
  class McqAnswer <<record>> { selectedIds : Set<String> }
  class TrueFalseAnswer <<record>> { value : boolean }
  class FibAnswer <<record>> { values : List<String> }
  class CodeAnswer <<record>> { language : Language\nsource : String\nevaluation : CodeEvaluation }
  class CodeEvaluation <<record>> { compiled : boolean\npassedWeight : BigDecimal\ntotalWeight : BigDecimal\nverdict : String }
  class ScoringRuleDto <<record>> { marks : BigDecimal\nnegativeMarks : BigDecimal\nmultiPolicy : MultiPolicy }
  enum MultiPolicy { ALL_OR_NOTHING\nPARTIAL }
  class ItemScore <<record>> { awarded : BigDecimal\nmax : BigDecimal\nexplanation : String\noverrideId : UUID }
  interface GradingFacade { + grade(versionId, Answer, ScoringRuleDto, examId) : ItemScore }
  Answer <|.. McqAnswer
  Answer <|.. TrueFalseAnswer
  Answer <|.. FibAnswer
  Answer <|.. CodeAnswer
  CodeAnswer *-- CodeEvaluation
}
package "assessment.domain.grading" {
  interface "GradingStrategy<P extends QuestionPayload, A extends Answer>" as GS {
    + grade(P payload, A answer, ScoringRule rule) : ItemScore
  }
  class SingleChoiceStrategy
  class MultiChoiceStrategy
  class TrueFalseStrategy
  class FillBlankStrategy
  class CodeStrategy
  class TimeBoundedRegex { + matches(pattern, input, Duration) : MatchResult }
  class GradingEngine {
    + grade(QuestionPayload, Answer, ScoringRule) : ItemScore
  }
  class GradingOverride <<Entity>> { examId\npaperItemId\nquestionId\npayloadOverride : QuestionPayload\nruleOverride : ScoringRuleDto }
  class GradingService { + grade(...) : ItemScore }
  GS <|.. SingleChoiceStrategy
  GS <|.. MultiChoiceStrategy
  GS <|.. TrueFalseStrategy
  GS <|.. FillBlankStrategy
  GS <|.. CodeStrategy
  FillBlankStrategy --> TimeBoundedRegex
  GradingEngine o-- GS
  GradingService --> GradingEngine
  GradingService ..> GradingOverride : applies if active
}
GradingService ..|> GradingFacade
@enduml
```

```java
final class GradingEngine {
  private final SingleChoiceStrategy single; private final MultiChoiceStrategy multi;
  private final TrueFalseStrategy tf; private final FillBlankStrategy fib; private final CodeStrategy code;

  private record Input(QuestionPayload payload, Answer answer) {}

  ItemScore grade(QuestionPayload payload, Answer answer, ScoringRule rule) {
    if (answer == null) return ItemScore.unanswered(rule.marks());                    // PRD:PAP-3 unanswered = 0
    return switch (new Input(payload, answer)) {
      case Input(McqPayload p, McqAnswer a) when p.mode() == SelectionMode.SINGLE -> single.grade(p, a, rule);
      case Input(McqPayload p, McqAnswer a)                                       -> multi.grade(p, a, rule);
      case Input(TrueFalsePayload p, TrueFalseAnswer a)                           -> tf.grade(p, a, rule);
      case Input(FibPayload p, FibAnswer a)                                       -> fib.grade(p, a, rule);
      case Input(CodePayload p, CodeAnswer a)                                     -> code.grade(p, a, rule);
      default -> throw new AnswerTypeMismatchException(payload.type(), answer.getClass());
    };
  }
}
```

`TimeBoundedRegex` wraps the input in a `CharSequence` whose `charAt` checks a deadline (50 ms) and throws. This is the standard way to bound `java.util.regex` backtracking (PRD:GRD-2).

Authoring-time checks (`RegexSafetyChecker`, PRD:QB-3) reject patterns over 200 characters, patterns that do not compile, back-references, and nested quantifiers such as `(a+)+`. They then run timed adversarial probes of up to 500 characters (the maximum answer length). Measured on Java 21: the JDK memoizes simple greedy loops, so the classic `(a+)+b` runs in linear time, but counted groups such as `(.*a){12}` are still polynomial of high degree. The timed probes are therefore the effective guard on this JVM, and the static rule is an engine-independent safety net.

### 3.3 Paper aggregate (assessment)

```plantuml
@startuml Paper
skinparam classAttributeIconSize 0
package "assessment.domain.paper" {
  class ExamPaper <<AggregateRoot, table=assessment.papers>> {
    - id : UUID
    - title : String
    - ownerId : UUID
    - status : PaperStatus
    - version : long <<@Version>>
    + addSection(...) : ExamSection
    + freeze(PoolFreezer) : void
    + validateForPublish(QuestionLookup) : ValidationResult
  }
  enum PaperStatus { DRAFT\nFROZEN }
  class ExamSection <<Entity>> {
    - id : UUID
    - ordinal : int
    - title : String
    - instructions : String
    - duration : Duration [0..1]
    - shuffleItems : boolean
  }
  class PaperItem <<Entity>> {
    - id : UUID
    - ordinal : int
    - selection : ItemSelection <<JSON>>
    - rule : ScoringRule <<Embedded>>
    - shuffleOptions : boolean
  }
  interface ItemSelection <<sealed>>
  class FixedSelection <<record>> { questionId : UUID }
  class PoolSelection <<record>> { bankId : UUID\ntagsAll : Set<String>\ndifficulty : Difficulty [0..1]\ncount : int }
  class ScoringRule <<Embeddable>> { marks\nnegativeMarks\nmultiPolicy }
  class PoolFreezer { + freeze(PaperItem) : List<UUID> }
  class PaperResolver { + resolve(ExamPaper, long seed) : ResolvedPaper }
  class PoolMember <<Entity, table=paper_pool_members>> { paperItemId\nquestionId }

  ExamPaper "1" *-- "1..10" ExamSection
  ExamSection "1" *-- "1..*" PaperItem
  PaperItem *-- ItemSelection
  PaperItem *-- ScoringRule
  ItemSelection <|.. FixedSelection
  ItemSelection <|.. PoolSelection
  PaperItem "1" -- "0..*" PoolMember : frozen pool >
  ExamPaper ..> PoolFreezer
  PaperResolver ..> ExamPaper
}
package "delivery.domain.attempt" {
  class PaperSnapshot <<Entity, table=delivery.paper_snapshots>> {
    - attemptId : UUID
    - seed : long
    - sections : List<SnapshotSection> <<JSON>>
  }
  class SnapshotSection <<record>> { ordinal\ndurationSeconds\nitems : List<SnapshotItem> }
  class SnapshotItem <<record>> { itemKey : String\npaperItemId : UUID\nquestionId : UUID\nrule : ScoringRuleDto\noptionOrder : List<String>\nopaqueToStable : Map<String,String> }
  PaperSnapshot *-- SnapshotSection
  SnapshotSection *-- SnapshotItem
}
PaperResolver ..> PaperSnapshot : ResolvedPaper → delivery builds
@enduml
```

`resolve(paper, seed)` is deterministic. The same seed gives the same questions and order, which makes snapshots reproducible for disputes. Pool sampling is without replacement across the whole attempt (PRD:SNP-1).

### 3.4 Attempt aggregate & state machine (delivery)

```plantuml
@startuml Attempt
skinparam classAttributeIconSize 0
package "delivery.domain.attempt" {
  enum AttemptState {
    NOT_STARTED\nREADY\nIN_PROGRESS\nPAUSED_BY_PROCTOR\nSUBMITTED\nAUTO_SUBMITTED\nTERMINATED\nGRADING\nGRADED
    + isCandidateTerminal() : boolean
  }
  enum AttemptCommand { PASS_CHECK\nSTART\nPAUSE\nRESUME\nSUBMIT\nAUTO_SUBMIT\nTERMINATE\nBEGIN_GRADING\nCOMPLETE_GRADING\nREGRADE }
  class AttemptTransitions <<final>> {
    - {static} TABLE : EnumMap<AttemptState, EnumMap<AttemptCommand, AttemptState>>
    + {static} next(AttemptState, AttemptCommand) : AttemptState
    + {static} allowed(AttemptState) : Set<AttemptCommand>
  }
  class ExamAttempt <<AggregateRoot, table=delivery.exam_attempts>> {
    - id : UUID
    - examId : UUID
    - userId : UUID
    - state : AttemptState
    - startedAt : Instant
    - deadlineAt : Instant
    - pausedAt : Instant
    - totalPaused : Duration
    - granted : Duration
    - extra : Duration
    - currentSection : int
    - sectionDeadlineAt : Instant
    - checkValidUntil : Instant
    - activeSessionId : String
    - version : long <<@Version>>
    - pendingEvents : List<AttemptLifecycleEvent> <<@Transient>>
    + markReady(SystemCheckResult, Instant) : void
    + start(StartContext, Instant) : void
    + pause(ActorRef, String reason, Instant) : void
    + resume(ActorRef, Instant) : void
    + extend(Duration, ActorRef, String reason, Instant) : void
    + submit(Instant) : void
    + autoSubmit(Instant) : void
    + terminate(ActorRef, String reason, Instant) : void
    + beginGrading() : void
    + completeGrading(BigDecimal total) : void
    + reopenForRegrade() : void
    + drainEvents() : List<AttemptLifecycleEvent>
  }
  class DeadlinePolicy <<pure>> {
    + {static} deadline(startedAt, duration, extra, hardCloseAt, totalPaused, granted) : Instant
    + {static} sectionDeadline(now, sectionDuration, factor, attemptDeadline) : Instant
  }
  class IllegalTransitionException
  ExamAttempt --> AttemptState
  ExamAttempt ..> AttemptTransitions
  ExamAttempt ..> DeadlinePolicy
  AttemptTransitions ..> AttemptCommand
  AttemptTransitions ..> IllegalTransitionException
}
@enduml
```

```java
final class AttemptTransitions {
  private static final EnumMap<AttemptState, EnumMap<AttemptCommand, AttemptState>> TABLE = new EnumMap<>(AttemptState.class);
  static {
    on(NOT_STARTED,       PASS_CHECK,       READY);
    on(READY,             PASS_CHECK,       READY);              // re-check refreshes checkValidUntil
    on(READY,             START,            IN_PROGRESS);
    on(IN_PROGRESS,       PAUSE,            PAUSED_BY_PROCTOR);
    on(PAUSED_BY_PROCTOR, RESUME,           IN_PROGRESS);
    on(IN_PROGRESS,       SUBMIT,           SUBMITTED);
    on(IN_PROGRESS,       AUTO_SUBMIT,      AUTO_SUBMITTED);
    on(IN_PROGRESS,       TERMINATE,        TERMINATED);
    on(PAUSED_BY_PROCTOR, TERMINATE,        TERMINATED);
    on(SUBMITTED,         BEGIN_GRADING,    GRADING);
    on(AUTO_SUBMITTED,    BEGIN_GRADING,    GRADING);
    on(TERMINATED,        BEGIN_GRADING,    GRADING);
    on(GRADING,           COMPLETE_GRADING, GRADED);
    on(GRADED,            REGRADE,          GRADING);
  }
  private static void on(AttemptState from, AttemptCommand cmd, AttemptState to) {
    TABLE.computeIfAbsent(from, k -> new EnumMap<>(AttemptCommand.class)).put(cmd, to);
  }
  static AttemptState next(AttemptState from, AttemptCommand cmd) {
    var to = TABLE.getOrDefault(from, new EnumMap<>(AttemptCommand.class)).get(cmd);
    if (to == null) throw new IllegalTransitionException(from, cmd);
    return to;
  }
}
```

Concurrency contract:
- Every command loads the attempt, applies the transition and saves with `@Version`.
- `OptimisticLockingFailureException` maps to HTTP 409 with the current state in the body (PRD:7.1).
- Schedulers (auto-submit, auto-resume) use the same aggregate methods. Their losing races are logged at DEBUG and dropped.
- Domain events drained from the aggregate are written to the outbox by the application service in the same transaction.

### 3.5 Exam configuration & capabilities (delivery)

```plantuml
@startuml Capabilities
skinparam classAttributeIconSize 0
package "delivery.domain.exam" {
  enum ProctoringCapability {
    LOCKDOWN
    SCREEN_SHARE_REQUIRED
    WEBCAM_REQUIRED
    AI_FACE_MONITORING
    EVIDENCE_SNAPSHOTS
    LIVE_PROCTORING
    + requires() : Set<ProctoringCapability>
    + requiresAnyOf() : Set<ProctoringCapability>
  }
  class CapabilitySet <<value>> {
    - values : EnumSet<ProctoringCapability>
    + {static} of(Collection) : CapabilitySet
    + has(ProctoringCapability) : boolean
    + requiresConsent() : boolean
    + validate() : ValidationResult
  }
  enum ProctoringPreset { NONE\nAI_ONLY\nHUMAN_LIVE\nHYBRID\n+ capabilities() : CapabilitySet }
  class ExamWindow <<value>> { entryOpensAt\nentryClosesAt\nhardCloseAt\nduration\n+ validate(now) }
  class Exam <<AggregateRoot, table=delivery.exams>> {
    - id : UUID
    - paperId : UUID
    - status : ExamStatus
    - window : ExamWindow <<Embedded>>
    - capabilities : CapabilitySet <<Converter → text[]>>
    - spotlightEnabled : boolean
    - releaseMode : ResultReleaseMode
    - visibility : ResultVisibility
    - snapshotLeadMinutes : int
    - maxPauseMinutes : int
    - evidenceRetentionDays : int
    - version : long <<@Version>>
    + publish(PaperFacade, Instant) : void
    + open() / close() / release() / archive() / cancel()
  }
  enum ExamStatus { DRAFT\nSCHEDULED\nOPEN\nCLOSED\nRESULTS_RELEASED\nARCHIVED\nCANCELLED }
  class Accommodation <<Entity, table=exam_candidates>> { extraTime : Duration\naccessibilityMode : boolean\n+ spotlightAllowed() : boolean }
  Exam *-- ExamWindow
  Exam *-- CapabilitySet
  CapabilitySet o-- ProctoringCapability
  ProctoringPreset ..> CapabilitySet
  Exam "1" -- "0..*" Accommodation
}
@enduml
```

The dependency rules from PRD:EXM-2 are encoded in `requires()` (for example, `AI_FACE_MONITORING.requires() = {WEBCAM_REQUIRED}` and `LIVE_PROCTORING.requires() = {WEBCAM_REQUIRED, SCREEN_SHARE_REQUIRED}`) and in `requiresAnyOf()` for `EVIDENCE_SNAPSHOTS`.

### 3.6 Proctoring & review (proctoring)

```plantuml
@startuml Proctoring
skinparam classAttributeIconSize 0
package "proctoring.domain" {
  enum Severity { INFO\nLOW\nMEDIUM\nHIGH\nCRITICAL }
  enum FlagCode {
    TAB_SWITCH(5,MEDIUM) ... CODE_SIMILARITY(25,CRITICAL)
    + weight() : int
    + severity() : Severity
    + capturesEvidence() : boolean
  }
  class RiskFlag <<Entity>> { id\nattemptId\nexamId\ncode\nsource\nclientTime\nreceivedAt\ndurationMs\noccurrences\ndismissed\nevidenceMissing }
  class RiskScorer <<pure>> {
    + score(List<RiskFlag>) : RiskAssessment
  }
  class RiskAssessment <<record>> { score : int\nband : Band\ncritical : int }
  enum Band { LOW\nMEDIUM\nHIGH }
  class AttemptRisk <<Entity>> { attemptId\nscore\nband\nversion }
  class ReviewCase <<AggregateRoot>> {
    - status : CaseStatus
    - band : Band
    - claimedBy : UUID
    - outcome : ReviewOutcome
    + claim(reviewer, now)
    + release()
    + resolve(outcome, note, actor)
    + reopen(admin, reason)
  }
  enum CaseStatus { OPEN\nIN_REVIEW\nRESOLVED }
  enum ReviewOutcome { CLEARED\nWARNING_RECORDED\nINVALIDATED }
  class EvidenceObject <<Entity>> { id\nattemptId\nflagId\nkind\nobjectKey\npurgeAfter\npurgedAt }
  RiskFlag --> FlagCode
  FlagCode --> Severity
  RiskScorer ..> RiskFlag
  RiskScorer --> RiskAssessment
  ReviewCase --> CaseStatus
  ReviewCase --> ReviewOutcome
  RiskFlag "1" -- "0..2" EvidenceObject
}
@enduml
```

`RiskScorer` implements PRD:FLG-3: sum of weights, each code capped at 3× its weight, dismissed flags excluded, and any CRITICAL flag forces HIGH.

### 3.7 Outbox (shared)

```plantuml
@startuml Outbox
skinparam classAttributeIconSize 0
package "shared.outbox" {
  class OutboxRow <<record>> {
    id : UUID
    createdAt : Instant
    aggregateType : String
    aggregateId : UUID
    topic : String
    messageKey : String
    eventType : String
    payload : JsonNode
    headers : Map<String,String>
  }
  class OutboxWriter {
    + append(topic, key, aggregateType, EventEnvelope) : void  <<@Transactional(MANDATORY)>>
  }
  class OutboxRelay {
    - leaderLock : ShedLock("outbox-relay")
    + onNotify() : void
    + drain(batch=500) : int
    - publish(OutboxRow) : CompletableFuture<SendResult>
  }
  class ProcessedEventGuard {
    + firstTime(consumerGroup, eventId) : boolean <<@Transactional(MANDATORY)>>
  }
  class EventEnvelope <<record>> { eventId\ntype\nschemaVersion\noccurredAt\naggregateId\ntraceparent\npayload }
  OutboxWriter ..> OutboxRow
  OutboxRelay ..> OutboxRow
  OutboxWriter ..> EventEnvelope
}
@enduml
```

Relay algorithm (leader only):
1. In one transaction: `SELECT … FROM infra.outbox_events WHERE published_at IS NULL ORDER BY created_at, id LIMIT 500 FOR UPDATE`.
2. Send all rows with an idempotent producer (preserves order per key with `max.in.flight.requests.per.connection ≤ 5`).
3. Await all futures and set `published_at = now()`. On a send failure, stop the batch at the first failed row (later rows stay unpublished, so order is preserved), increment `publish_attempts`, record `last_error`, and back off.
4. A crash between send and mark causes a duplicate publish. Consumers dedupe via `ProcessedEventGuard`.

---

## 4. End-to-End Sequence Diagrams

### 4.1 System Check, T0 cached paper load, single-session lock

```plantuml
@startuml SystemCheckAndStart
autonumber
actor Candidate
participant "SPA" as SPA
participant "Proxy" as PX
participant "delivery\nSystemCheckService" as SC
participant "delivery\nAttemptService" as AS
participant "shared\nSessionLock" as SL
database "Redis" as R
database "PostgreSQL" as PG
participant "MinIO" as M
participant "OutboxRelay" as OR
queue "Kafka" as K

== System Check (T0 − 60 min .. entryClosesAt) ==
Candidate -> SPA : open exam
SPA -> PX : GET /api/attempts/{id}/system-check/config
PX -> SC
SC -> PG : load attempt + exam config (capabilities, consent version)
SC --> SPA : required steps, consent text, thresholds
SPA -> SPA : browser/API checks, bandwidth probe, clock offset,\nscreen.isExtended, getUserMedia, getDisplayMedia(displaySurface=monitor),\nFaceLandmarker baseline (1 face, frontal)
SPA -> PX : POST /api/attempts/{id}/baseline/presign
PX -> SC : rate-limit rl:presign:{attemptId}
SC --> SPA : {postUrl (public host), formFields (policy, signature, key), expiresIn: 60}
SPA -> M : POST multipart baseline.jpg (via files.* proxy; MinIO enforces size/type)
SPA -> PX : POST /api/attempts/{id}/consent {version, decision: ACCEPTED}
SC -> PG : insert consent
SPA -> PX : POST /api/attempts/{id}/system-check {results, baselineKey, pose}
SC -> M : HEAD baselineKey (exists, size ≤ 500 KB)
SC -> PG : BEGIN; insert system_check;\nattempt.markReady() (NOT_STARTED→READY, @Version);\noutbox(audit.trail.immutable); COMMIT
SC --> SPA : READY, checkValidUntil

== Snapshot pre-warm (T0 − snapshotLeadMinutes, leader job) ==
note over AS, R : SnapshotJob: for each eligible candidate (batches of 50):\nPaperFacade.resolveForAttempt(paperId, seed) → build PaperSnapshot\nINSERT delivery.paper_snapshots ON CONFLICT DO NOTHING;\nSET snap:{attemptId} (TTL = hardCloseAt + maxExtension + 2h − now);\nQuestionContentFacade.studentViews → SET qv:{versionId} (TTL 24h)

== T0 start ==
Candidate -> SPA : enter access code, Start
SPA -> PX : POST /api/attempts/{id}/start {accessCode} (cookie JWT, CSRF)
PX -> AS
AS -> R : rate-limit rl:access:{attemptId}
AS -> SL : acquire(attemptId, sessionId)
SL -> R : SET attempt:lock:{attemptId} {sessionId} NX PX 60000
alt lock held by another live session
  SL --> AS : HELD
  AS --> SPA : 409 EXAM_OPEN_ELSEWHERE
else acquired (or expired → takeover)
  AS -> PG : BEGIN; SELECT attempt (version n)
  AS -> AS : guards: window, checkValidUntil, accessCode hash, consent
  AS -> AS : attempt.start() → READY→IN_PROGRESS; deadline = DeadlinePolicy(...)
  AS -> PG : UPDATE … SET version=n+1 WHERE id=? AND version=n;\noutbox(exam.attempt.lifecycle: Started); outbox(audit)\n[if takeover: outbox(proctoring flag DEVICE_CHANGE)]; COMMIT
  AS -> R : GET snap:{attemptId}
  alt cache miss
    AS -> PG : SELECT paper_snapshots WHERE attempt_id=?
    AS -> R : SET snap:{attemptId}
  end
  AS -> R : MGET qv:{versionIds of section 1}
  AS -> R : ZADD hb:attempts now attemptId
  AS --> SPA : 200 {state, serverTime, deadline, sectionDeadline, section1 items (opaque option ids), watermark{name,id,ip}}
end
OR -> PG : LISTEN outbox_new → drain
OR -> K : exam.attempt.lifecycle (key=attemptId), audit.trail.immutable
SPA -> PX : WS CONNECT /ws (cookie) ; SUBSCRIBE /user/queue/attempt-events
loop every 15 s
  SPA -> PX : SEND /app/attempts/{id}/heartbeat {seq, media, fullscreen, isExtended, tracker}
  PX -> AS : renew lock (Lua compare-and-pexpire) ; ZADD hb:attempts
  AS --> SPA : /user/queue/heartbeat-ack {serverTime, deadline, state}
end
@enduml
```

### 4.2 Offline-resilient autosave

```plantuml
@startuml Autosave
autonumber
actor Candidate
participant "SPA\nAnswerStore" as S
database "IndexedDB" as IDB
participant "Proxy" as PX
participant "delivery\nAutosaveService" as AV
database "Redis" as R
database "PostgreSQL" as PG

Candidate -> S : change answer (item i)
S -> S : seq[i] += 1
S -> IDB : put {attemptId, itemKey, clientSeq, payload, acked:false}
S -> S : debounce 800 ms
S -> PX : PUT /api/attempts/{id}/answers/{itemKey}\n{clientSeq, payload}
alt network failure / 5xx / timeout(5s)
  S -> S : mark pending; backoff 1s→2s→…→30s
  S -> S : UI "Offline — N pending"
  ...connectivity restored (online event or successful heartbeat)...
  S -> IDB : read unacked ordered by (itemKey, clientSeq)
  S -> PX : PUT (latest clientSeq per item only)
end
PX -> AV
AV -> R : rate-limit rl:save:{attemptId} (10/s)
AV -> R : GET snap:{attemptId} → item exists? section unlocked? opaque ids valid?
AV -> PG : single statement:\nINSERT INTO delivery.answers (...) SELECT … FROM delivery.exam_attempts a\nWHERE a.id=:attempt AND a.status='IN_PROGRESS' AND now() <= a.deadline_at + interval '5 s'\nAND (a.section_deadline_at IS NULL OR item section = current) \nON CONFLICT (attempt_id,item_key) DO UPDATE SET … WHERE answers.client_seq < EXCLUDED.client_seq\nRETURNING client_seq
AV -> PG : INSERT delivery.answer_revisions (append-only)
alt row returned or existing seq ≥ clientSeq
  AV --> S : 200 {ackedSeq}
  S -> IDB : mark acked where clientSeq ≤ ackedSeq
else attempt not accepting (deadline+grace passed / not IN_PROGRESS)
  AV -> PG : INSERT late_answer_submissions; outbox(flag LATE_SYNC_REJECTED)
  AV --> S : 409 ATTEMPT_CLOSED {state}
  S -> IDB : keep entry flagged rejected; show submitted screen
else invalid payload
  AV --> S : 400 problem+json (no retry)
end
note over S, IDB : On reload: GET /api/attempts/{id}/state returns acked answers + seqs;\nIDB entries with higher clientSeq are re-flushed (PRD:SAV-6).\nIDB cleared after submit ack.
@enduml
```

### 4.3 Code submission pipeline (P3)

```plantuml
@startuml CodeSubmission
autonumber
actor Candidate
participant "SPA (Monaco)" as SPA
participant "execution\nCodeSubmissionController" as CC
participant "delivery\nAttemptQueryFacade" as DQ
database "Redis" as R
database "PostgreSQL" as PG
participant "OutboxRelay" as OR
queue "Kafka" as K
participant "execution\nSubmissionWorker" as W
participant "assessment\nCodeSpecFacade" as CS
participant "Judge0 API" as J
participant "delivery\nCodeGradingListener" as DG
participant "assessment\nGradingFacade" as GF
participant "execution\nVerdictNotifier" as VN
participant "WsFanout" as WF

Candidate -> SPA : Submit
SPA -> CC : POST /api/attempts/{id}/code/{itemKey}/submissions {language, source}
CC -> R : rl:submit:{attemptId}:{itemKey} (1/30s, max 10)
CC -> DQ : codeItemContext(attemptId, itemKey, user)
DQ --> CC : {questionVersionId, IN_PROGRESS}
CC -> PG : BEGIN; INSERT execution.code_submissions(status=QUEUED, kind=SUBMIT);\noutbox(code.submission.requested, key=attemptId); COMMIT
CC --> SPA : 202 {submissionId, status: QUEUED}
OR -> K : code.submission.requested
K -> W : poll (group execution-submit-workers)
W -> PG : processed_events guard; UPDATE status=RUNNING
W -> R : LeaseSemaphore.acquire(judge0:leases, ttl=120s)
alt no permit
  W -> W : pause partition; resume when permit available
end
W -> CS : spec(versionId), hiddenTests(versionId)
W -> J : POST /submissions/batch?base64_encoded=true\n(one per hidden test; cpu/mem limits; X-Auth-Token)
J --> W : tokens[]
loop poll every 500 ms (max wall = tests × (cpu×2) + 30 s)
  W -> J : GET /submissions/batch?tokens=…&fields=status,time,memory,stdout,compile_output
end
W -> R : release lease
alt all finished
  W -> W : map verdicts; passedWeight / totalWeight
  W -> PG : BEGIN; UPDATE code_submissions(COMPLETED, results jsonb);\noutbox(code.evaluation.completed {final:false, …}); COMMIT
else Judge0 error/timeout
  W -> K : rethrow → retry topic (backoff 5s, 30s, 2m, 10m)
  note right : after last retry → code.submission.dlq;\nDLQ handler sets EVALUATION_FAILED + examiner alert
end
OR -> K : code.evaluation.completed
K -> VN : group execution-verdict-notifier
VN -> WF : PUBLISH ws:fanout {user, /queue/code-results, payload}
WF -> SPA : (node holding session) STOMP /user/queue/code-results
K -> DG : group delivery-code-grading
DG -> DG : ignore unless final=true
note over DG : final=true events come from FinalEvaluationService\non attempt end (PRD:COD-5); reuses last result if source unchanged
DG -> GF : grade(versionId, CodeAnswer{evaluation}, rule, examId)
GF --> DG : ItemScore
DG -> PG : upsert item_scores; if all items SCORED → attempt.completeGrading();\noutbox(lifecycle Graded)
@enduml
```

The Run path differs:
- `RunService` checks `rl:run:*`, stores `run:{runId}` in Redis (status QUEUED, TTL 15 min) and produces `code.run.requested` directly.
- `RunWorker` (group `execution-run-workers`) executes sample tests with the same semaphore, drawing from a reserved Run share. The semaphore defines two pools: `judge0:leases:run` (2 permits) and `judge0:leases:submit` (6 permits).
- The result goes to `run:{runId}`, and a WS push is sent. Nothing touches PostgreSQL.

### 4.4 AI proctoring violation flow (P2)

```plantuml
@startuml AIViolation
autonumber
participant "MediaPipe\n(Web Worker)" as MP
participant "SPA\nIntegrityMonitor" as IM
participant "Proxy" as PX
participant "proctoring\nEvidenceService" as EV
participant "MinIO" as M
participant "proctoring\nTelemetryService" as TS
database "Redis" as R
database "PostgreSQL" as PG
participant "OutboxRelay" as OR
queue "Kafka" as K
participant "ReviewIndexer" as RI
participant "ProctorAlertListener" as PA
participant "WsFanout" as WF
actor Proctor

MP -> IM : per-frame result (faces, yaw, pitch) at adaptive 5–10 fps
IM -> IM : debounce: FACE_MISSING ≥5s / MULTIPLE_FACES ≥3s /\nHEAD_POSE beyond baseline±threshold ≥5s;\nmerge same code within 10s
IM -> IM : capture webcam frame (≤640px JPEG) [+ screen frame ≤1280px]
IM -> PX : POST /api/attempts/{id}/evidence/presign {kinds:[WEBCAM,SCREEN]}
PX -> EV : rl:presign:{attemptId} (6/min); attempt IN_PROGRESS & EVIDENCE_SNAPSHOTS
EV --> IM : [{postUrl, formFields(policy: key=evidence/{examId}/{attemptId}/{uuid}.jpg,\ncontent-length-range 1..512000, Content-Type image/jpeg, exp 60s)}]
IM -> M : POST multipart (policy enforced by MinIO)
IM -> PX : POST /api/attempts/{id}/telemetry {batchId, flags:[{seq, code, clientTime, durationMs, occurrences, evidenceKeys}]}
PX -> TS
TS -> TS : validate codes allowed for capabilities; clamp durations
TS -> M : HEAD each evidenceKey (exists, size); missing → evidenceMissing=true
TS -> PG : BEGIN; INSERT risk_flags ON CONFLICT (attempt_id,batch_id,client_seq) DO NOTHING;\nINSERT evidence_objects;\noutbox(proctoring.telemetry.flagged, key=attemptId); outbox(audit); COMMIT
TS --> IM : 202
OR -> K : proctoring.telemetry.flagged
K -> RI : group proctoring-review-indexer
RI -> PG : guard; recompute attempt_risk via RiskScorer (@Version);\nif band ≥ MEDIUM or CRITICAL: upsert review_case (OPEN / band upgrade);\noutbox(proctoring.review.lifecycle OPENED|BAND_CHANGED)
RI -> R : HSET risk:{attemptId}
K -> PA : group proctoring-alerts
PA -> WF : PUBLISH ws:fanout {topic:/topic/exams/{examId}/alerts, payload}
WF -> Proctor : STOMP alert (assigned proctors subscribed)
Proctor -> PX : GET /api/evidence/{evidenceId}/url
PX -> EV : authorize (assigned/owner); audit evidence view
EV --> Proctor : presigned GET (5 min)

== Silenced tracker detection ==
note over R, TS : HeartbeatMonitor (leader, every 5 s):\nZRANGEBYSCORE hb:attempts -inf now-45s → HEARTBEAT_LOST\nZRANGEBYSCORE hb:tracker -inf now-30s (attempt still in hb:attempts) → TRACKER_SILENT\nboth written as server-sourced flags via same outbox path
@enduml
```

---

## 5. PostgreSQL DDL, Redis Keyspace, Kafka Topics

### 5.1 Conventions
- IDs are UUIDv7, generated in the app (time-ordered, index-friendly). All timestamps are `timestamptz`, and the session time zone is UTC.
- Money-like values use `numeric(8,2)`.
- Enums are `text` with `CHECK` constraints, mapped with `@Enumerated(STRING)`.
- Flyway runs as `exam_owner`; the app runs as `exam_app` with least privilege (Section 6.4). Migrations live in `db/migration/V{n}__{module}_{desc}.sql`, and each touches only its own schema.

### 5.2 DDL

```sql
-- ============ 0. bootstrap ============
CREATE SCHEMA IF NOT EXISTS identity;
CREATE SCHEMA IF NOT EXISTS assessment;
CREATE SCHEMA IF NOT EXISTS delivery;
CREATE SCHEMA IF NOT EXISTS proctoring;
CREATE SCHEMA IF NOT EXISTS execution;
CREATE SCHEMA IF NOT EXISTS audit;
CREATE SCHEMA IF NOT EXISTS infra;

-- ============ infra ============
CREATE TABLE infra.outbox_events (
  id                uuid        NOT NULL,
  created_at        timestamptz NOT NULL DEFAULT now(),
  aggregate_type    text        NOT NULL,
  aggregate_id      uuid        NOT NULL,
  topic             text        NOT NULL,
  message_key       text        NOT NULL,
  event_type        text        NOT NULL,
  payload           jsonb       NOT NULL,
  headers           jsonb       NOT NULL DEFAULT '{}'::jsonb,
  published_at      timestamptz,
  publish_attempts  int         NOT NULL DEFAULT 0,
  last_error        text,
  PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

CREATE INDEX ix_outbox_unpublished ON infra.outbox_events (created_at, id) WHERE published_at IS NULL;
CREATE TABLE infra.outbox_events_default PARTITION OF infra.outbox_events DEFAULT;

CREATE FUNCTION infra.notify_outbox() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN PERFORM pg_notify('outbox_new', ''); RETURN NULL; END $$;
CREATE TRIGGER trg_outbox_notify AFTER INSERT ON infra.outbox_events
  FOR EACH STATEMENT EXECUTE FUNCTION infra.notify_outbox();

CREATE TABLE infra.processed_events (
  consumer_group text        NOT NULL,
  event_id       uuid        NOT NULL,
  processed_at   timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (consumer_group, event_id)
);
CREATE INDEX ix_processed_events_age ON infra.processed_events (processed_at);

CREATE TABLE infra.idempotency_keys (
  key           text        NOT NULL,
  user_id       uuid        NOT NULL,
  request_hash  text        NOT NULL,
  status_code   int         NOT NULL,
  response_body jsonb,
  created_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, key)
);

CREATE OR REPLACE FUNCTION infra.ensure_range_partitions(parent regclass, step interval, ahead int)
RETURNS void LANGUAGE plpgsql AS $$
DECLARE
  base   timestamptz := CASE WHEN step = interval '1 day' THEN date_trunc('day', now()) ELSE date_trunc('month', now()) END;
  fmt    text        := CASE WHEN step = interval '1 day' THEN 'YYYYMMDD' ELSE 'YYYYMM' END;
  i      int;
  lo     timestamptz;
  hi     timestamptz;
BEGIN
  FOR i IN 0..ahead LOOP
    lo := base + step * i;
    hi := base + step * (i + 1);
    EXECUTE format('CREATE TABLE IF NOT EXISTS %s_p%s PARTITION OF %s FOR VALUES FROM (%L) TO (%L)',
                   parent::text, to_char(lo, fmt), parent::text, lo, hi);
  END LOOP;
END $$;

SELECT infra.ensure_range_partitions('infra.outbox_events', interval '1 day', 7);

-- ============ identity ============
CREATE TABLE identity.users (
  id                          uuid PRIMARY KEY,
  email                       text        NOT NULL,
  full_name                   text        NOT NULL,
  external_id                 text,
  role                        text        NOT NULL CHECK (role IN ('ADMIN','EXAMINER','PROCTOR','STUDENT')),
  password_hash               text,
  status                      text        NOT NULL DEFAULT 'INVITED' CHECK (status IN ('INVITED','ACTIVE','DEACTIVATED','ANONYMIZED')),
  default_extra_time_pct      smallint    NOT NULL DEFAULT 0 CHECK (default_extra_time_pct BETWEEN 0 AND 100),
  default_accessibility_mode  boolean     NOT NULL DEFAULT false,
  tokens_valid_after          timestamptz NOT NULL DEFAULT now(),
  failed_login_count          int         NOT NULL DEFAULT 0,
  locked_until                timestamptz,
  created_at                  timestamptz NOT NULL DEFAULT now(),
  updated_at                  timestamptz NOT NULL DEFAULT now(),
  version                     bigint      NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_users_email ON identity.users (lower(email));
CREATE UNIQUE INDEX ux_users_external_id ON identity.users (external_id) WHERE external_id IS NOT NULL;
CREATE INDEX ix_users_role_status ON identity.users (role, status);
-- V14 (PRD AUTH-8/9, USR-6): email_verified (false only for a password self sign-up), google_subject (unique when set),
-- gender / gender_self_described / contact_number (+91, ten digits) / college, all optional and CHECK-constrained.

CREATE TABLE identity.cohorts (
  id         uuid PRIMARY KEY,
  code       text NOT NULL UNIQUE,
  name       text NOT NULL,
  created_by uuid NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  version    bigint NOT NULL DEFAULT 0
);

CREATE TABLE identity.cohort_members (
  cohort_id uuid NOT NULL REFERENCES identity.cohorts(id) ON DELETE CASCADE,
  user_id   uuid NOT NULL REFERENCES identity.users(id),
  added_at  timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (cohort_id, user_id)
);
CREATE INDEX ix_cohort_members_user ON identity.cohort_members (user_id);

CREATE TABLE identity.refresh_tokens (
  id           uuid PRIMARY KEY,
  user_id      uuid        NOT NULL REFERENCES identity.users(id),
  family_id    uuid        NOT NULL,
  token_hash   bytea       NOT NULL UNIQUE,
  expires_at   timestamptz NOT NULL,
  revoked_at   timestamptz,
  replaced_by  uuid,
  created_at   timestamptz NOT NULL DEFAULT now(),
  ip           inet,
  user_agent   text
);
CREATE INDEX ix_refresh_user_active ON identity.refresh_tokens (user_id) WHERE revoked_at IS NULL;

CREATE TABLE identity.action_tokens (
  id         uuid PRIMARY KEY,
  user_id    uuid        NOT NULL REFERENCES identity.users(id),
  purpose    text        NOT NULL CHECK (purpose IN ('INVITE','PASSWORD_RESET')),
  token_hash bytea       NOT NULL UNIQUE,
  expires_at timestamptz NOT NULL,
  used_at    timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE identity.privacy_requests (
  id              uuid PRIMARY KEY,
  user_id         uuid        NOT NULL REFERENCES identity.users(id),
  kind            text        NOT NULL CHECK (kind IN ('EXPORT','ERASURE')),
  status          text        NOT NULL CHECK (status IN ('RECEIVED','DEFERRED','IN_PROGRESS','COMPLETED','REJECTED')),
  deferral_reason text,
  modules_pending text[]      NOT NULL DEFAULT '{}',
  export_object_key text,
  requested_at    timestamptz NOT NULL DEFAULT now(),
  due_at          timestamptz NOT NULL,
  completed_at    timestamptz,
  version         bigint      NOT NULL DEFAULT 0
);
CREATE INDEX ix_privacy_open ON identity.privacy_requests (status, due_at) WHERE status <> 'COMPLETED';

-- ============ assessment ============
CREATE TABLE assessment.question_banks (
  id          uuid PRIMARY KEY,
  name        text NOT NULL,
  description text,
  owner_id    uuid NOT NULL,
  created_at  timestamptz NOT NULL DEFAULT now(),
  version     bigint NOT NULL DEFAULT 0
);

CREATE TABLE assessment.questions (
  id            uuid PRIMARY KEY,
  lineage_id    uuid         NOT NULL,
  version_no    int          NOT NULL CHECK (version_no >= 1),
  bank_id       uuid         NOT NULL REFERENCES assessment.question_banks(id),
  type          text         NOT NULL CHECK (type IN ('MCQ_SINGLE','MCQ_MULTI','TRUE_FALSE','FILL_BLANK','CODE')),
  status        text         NOT NULL CHECK (status IN ('DRAFT','PUBLISHED','ARCHIVED')),
  is_current    boolean      NOT NULL DEFAULT false,
  stem          text         NOT NULL,
  difficulty    text         NOT NULL CHECK (difficulty IN ('EASY','MEDIUM','HARD')),
  tags          text[]       NOT NULL DEFAULT '{}',
  default_marks numeric(8,2) NOT NULL CHECK (default_marks > 0),
  payload       jsonb        NOT NULL,
  metadata      jsonb        NOT NULL DEFAULT '{}'::jsonb,
  created_by    uuid         NOT NULL,
  created_at    timestamptz  NOT NULL DEFAULT now(),
  published_at  timestamptz,
  row_version   bigint       NOT NULL DEFAULT 0,
  UNIQUE (lineage_id, version_no),
  CONSTRAINT ck_payload_kind CHECK (
       (type IN ('MCQ_SINGLE','MCQ_MULTI') AND payload->>'kind' = 'MCQ')
    OR (type NOT IN ('MCQ_SINGLE','MCQ_MULTI') AND payload->>'kind' = type)),
  CONSTRAINT ck_published_at CHECK ((status = 'DRAFT') = (published_at IS NULL))
);
CREATE UNIQUE INDEX ux_questions_one_draft   ON assessment.questions (lineage_id) WHERE status = 'DRAFT';
CREATE UNIQUE INDEX ux_questions_one_current ON assessment.questions (lineage_id) WHERE is_current;
CREATE INDEX ix_questions_pool ON assessment.questions (bank_id, difficulty, type) WHERE status = 'PUBLISHED' AND is_current;
CREATE INDEX gin_questions_tags ON assessment.questions USING gin (tags);
CREATE INDEX gin_questions_metadata ON assessment.questions USING gin (metadata jsonb_path_ops);

CREATE FUNCTION assessment.protect_published_question() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.status <> 'DRAFT' THEN RAISE EXCEPTION 'published question % is immutable', OLD.id; END IF;
    RETURN OLD;
  END IF;
  IF OLD.status <> 'DRAFT' AND (
       (NEW.lineage_id, NEW.version_no, NEW.bank_id, NEW.type, NEW.stem, NEW.difficulty, NEW.tags, NEW.default_marks, NEW.payload)
       IS DISTINCT FROM
       (OLD.lineage_id, OLD.version_no, OLD.bank_id, OLD.type, OLD.stem, OLD.difficulty, OLD.tags, OLD.default_marks, OLD.payload)
     OR (OLD.status = 'ARCHIVED' AND NEW.status <> 'ARCHIVED')
     OR (OLD.status = 'PUBLISHED' AND NEW.status NOT IN ('PUBLISHED','ARCHIVED'))) THEN
    RAISE EXCEPTION 'published question % is immutable (only is_current/status→ARCHIVED may change)', OLD.id;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_protect_published BEFORE UPDATE OR DELETE ON assessment.questions
  FOR EACH ROW EXECUTE FUNCTION assessment.protect_published_question();

CREATE TABLE assessment.hidden_test_cases (
  id              uuid PRIMARY KEY,
  question_id     uuid         NOT NULL REFERENCES assessment.questions(id),
  ordinal         int          NOT NULL,
  input           text         NOT NULL CHECK (octet_length(input) <= 1048576),
  expected_output text         NOT NULL CHECK (octet_length(expected_output) <= 1048576),
  weight          numeric(6,2) NOT NULL DEFAULT 1 CHECK (weight > 0),
  created_at      timestamptz  NOT NULL DEFAULT now(),
  UNIQUE (question_id, ordinal)
);

CREATE TABLE assessment.papers (
  id         uuid PRIMARY KEY,
  title      text NOT NULL,
  owner_id   uuid NOT NULL,
  status     text NOT NULL CHECK (status IN ('DRAFT','FROZEN')),
  frozen_at  timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  version    bigint NOT NULL DEFAULT 0
);

CREATE TABLE assessment.paper_sections (
  id               uuid PRIMARY KEY,
  paper_id         uuid NOT NULL REFERENCES assessment.papers(id) ON DELETE CASCADE,
  ordinal          int  NOT NULL CHECK (ordinal BETWEEN 1 AND 10),
  title            text NOT NULL,
  instructions     text,
  duration_seconds int  CHECK (duration_seconds IS NULL OR duration_seconds > 0),
  shuffle_items    boolean NOT NULL DEFAULT false,
  UNIQUE (paper_id, ordinal)
);

CREATE TABLE assessment.paper_items (
  id              uuid PRIMARY KEY,
  section_id      uuid         NOT NULL REFERENCES assessment.paper_sections(id) ON DELETE CASCADE,
  ordinal         int          NOT NULL,
  selection       jsonb        NOT NULL,
  marks           numeric(8,2) NOT NULL CHECK (marks > 0),
  negative_marks  numeric(8,2) NOT NULL DEFAULT 0 CHECK (negative_marks >= 0),
  multi_policy    text         CHECK (multi_policy IN ('ALL_OR_NOTHING','PARTIAL')),
  shuffle_options boolean      NOT NULL DEFAULT true,
  UNIQUE (section_id, ordinal),
  CHECK (negative_marks <= marks),
  CHECK (selection->>'kind' IN ('FIXED','POOL'))
);

CREATE TABLE assessment.paper_pool_members (
  paper_item_id uuid NOT NULL REFERENCES assessment.paper_items(id) ON DELETE CASCADE,
  question_id   uuid NOT NULL REFERENCES assessment.questions(id),
  PRIMARY KEY (paper_item_id, question_id)
);

CREATE TABLE assessment.grading_overrides (
  id               uuid PRIMARY KEY,
  exam_id          uuid        NOT NULL,
  paper_item_id    uuid        NOT NULL REFERENCES assessment.paper_items(id),
  question_id      uuid        NOT NULL REFERENCES assessment.questions(id),
  payload_override jsonb,
  rule_override    jsonb,
  reason           text        NOT NULL,
  created_by       uuid        NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  superseded_at    timestamptz,
  CHECK (payload_override IS NOT NULL OR rule_override IS NOT NULL)
);
CREATE UNIQUE INDEX ux_override_active ON assessment.grading_overrides (exam_id, paper_item_id, question_id) WHERE superseded_at IS NULL;

-- ============ delivery ============
CREATE TABLE delivery.exams (
  id                       uuid PRIMARY KEY,
  paper_id                 uuid        NOT NULL,
  title                    text        NOT NULL,
  instructions             text,
  owner_id                 uuid        NOT NULL,
  status                   text        NOT NULL CHECK (status IN ('DRAFT','SCHEDULED','OPEN','CLOSED','RESULTS_RELEASED','ARCHIVED','CANCELLED')),
  entry_opens_at           timestamptz NOT NULL,
  entry_closes_at          timestamptz NOT NULL,
  hard_close_at            timestamptz NOT NULL,
  duration_seconds         int         NOT NULL CHECK (duration_seconds > 0),
  access_code_hash         text,
  capabilities             text[]      NOT NULL DEFAULT '{}',
  spotlight_enabled        boolean     NOT NULL DEFAULT false,
  spotlight_radius_px      smallint    NOT NULL DEFAULT 120 CHECK (spotlight_radius_px BETWEEN 80 AND 200),
  result_release_mode      text        NOT NULL CHECK (result_release_mode IN ('MANUAL','AT_HARD_CLOSE','AFTER_REVIEW')),
  result_visibility        text        NOT NULL CHECK (result_visibility IN ('SCORE_ONLY','SECTION_BREAKDOWN','FULL_REVIEW')),
  floor_total_at_zero      boolean     NOT NULL DEFAULT false,
  snapshot_lead_minutes    smallint    NOT NULL DEFAULT 30 CHECK (snapshot_lead_minutes BETWEEN 10 AND 120),
  max_pause_minutes        smallint    NOT NULL DEFAULT 15 CHECK (max_pause_minutes BETWEEN 1 AND 60),
  evidence_retention_days  smallint    NOT NULL DEFAULT 90 CHECK (evidence_retention_days BETWEEN 30 AND 180),
  consent_version          text,
  snapshot_job_status      text        NOT NULL DEFAULT 'NOT_STARTED' CHECK (snapshot_job_status IN ('NOT_STARTED','RUNNING','COMPLETED','PARTIAL_FAILURE')),
  published_at             timestamptz,
  closed_at                timestamptz,
  released_at              timestamptz,
  created_at               timestamptz NOT NULL DEFAULT now(),
  version                  bigint      NOT NULL DEFAULT 0,
  CHECK (entry_opens_at < entry_closes_at AND entry_closes_at <= hard_close_at),
  CHECK (hard_close_at - entry_opens_at >= make_interval(secs => duration_seconds)),
  CHECK (capabilities <@ ARRAY['LOCKDOWN','SCREEN_SHARE_REQUIRED','WEBCAM_REQUIRED','AI_FACE_MONITORING','EVIDENCE_SNAPSHOTS','LIVE_PROCTORING']::text[])
);
CREATE INDEX ix_exams_status_open ON delivery.exams (status, entry_opens_at);
CREATE INDEX ix_exams_owner ON delivery.exams (owner_id, created_at DESC);

CREATE TABLE delivery.exam_owners (
  exam_id uuid NOT NULL REFERENCES delivery.exams(id) ON DELETE CASCADE,
  user_id uuid NOT NULL,
  PRIMARY KEY (exam_id, user_id)
);
CREATE TABLE delivery.exam_cohorts (
  exam_id   uuid NOT NULL REFERENCES delivery.exams(id) ON DELETE CASCADE,
  cohort_id uuid NOT NULL,
  PRIMARY KEY (exam_id, cohort_id)
);
CREATE TABLE delivery.exam_candidates (
  exam_id            uuid        NOT NULL REFERENCES delivery.exams(id) ON DELETE CASCADE,
  user_id            uuid        NOT NULL,
  source             text        NOT NULL CHECK (source IN ('COHORT','INDIVIDUAL')),
  extra_time_seconds int         NOT NULL DEFAULT 0 CHECK (extra_time_seconds >= 0),
  accessibility_mode boolean     NOT NULL DEFAULT false,
  notes              text,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (exam_id, user_id)
);
CREATE TABLE delivery.proctor_assignments (
  exam_id      uuid NOT NULL REFERENCES delivery.exams(id) ON DELETE CASCADE,
  proctor_id   uuid NOT NULL,
  candidate_id uuid,                                   -- NULL = all candidates of exam
  UNIQUE NULLS NOT DISTINCT (exam_id, proctor_id, candidate_id)
);
CREATE INDEX ix_proctor_assign_proctor ON delivery.proctor_assignments (proctor_id, exam_id);

CREATE TABLE delivery.exam_attempts (
  id                     uuid PRIMARY KEY,
  exam_id                uuid         NOT NULL REFERENCES delivery.exams(id),
  user_id                uuid         NOT NULL,
  status                 text         NOT NULL CHECK (status IN ('NOT_STARTED','READY','IN_PROGRESS','PAUSED_BY_PROCTOR','SUBMITTED','AUTO_SUBMITTED','TERMINATED','GRADING','GRADED')),
  started_at             timestamptz,
  deadline_at            timestamptz,
  paused_at              timestamptz,
  total_paused_seconds   int          NOT NULL DEFAULT 0,
  granted_seconds        int          NOT NULL DEFAULT 0,
  extra_seconds          int          NOT NULL DEFAULT 0,
  accessibility_mode     boolean      NOT NULL DEFAULT false,
  current_section        smallint     NOT NULL DEFAULT 1,
  section_deadline_at    timestamptz,
  check_valid_until      timestamptz,
  active_session_id      text,
  session_seen_at        timestamptz,                -- degraded-lock heartbeat when Redis is down (PRD F8; added M5)
  submitted_at           timestamptz,
  receipt_id             text UNIQUE,
  terminated_reason      text,
  total_score            numeric(8,2),
  review_hold            boolean      NOT NULL DEFAULT false,
  invalidated            boolean      NOT NULL DEFAULT false,
  created_at             timestamptz  NOT NULL DEFAULT now(),
  version                bigint       NOT NULL DEFAULT 0,
  UNIQUE (exam_id, user_id),
  CHECK ((status = 'PAUSED_BY_PROCTOR') = (paused_at IS NOT NULL))
);
CREATE INDEX ix_attempts_due       ON delivery.exam_attempts (deadline_at)  WHERE status = 'IN_PROGRESS';
CREATE INDEX ix_attempts_paused    ON delivery.exam_attempts (paused_at)    WHERE status = 'PAUSED_BY_PROCTOR';
CREATE INDEX ix_attempts_exam_stat ON delivery.exam_attempts (exam_id, status);
CREATE INDEX ix_attempts_user      ON delivery.exam_attempts (user_id, created_at DESC);

CREATE TABLE delivery.paper_snapshots (
  attempt_id   uuid PRIMARY KEY REFERENCES delivery.exam_attempts(id),
  exam_id      uuid        NOT NULL,
  seed         bigint      NOT NULL,
  content      jsonb       NOT NULL,
  generated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_snapshots_exam ON delivery.paper_snapshots (exam_id);

-- PRD SNP-3: per-candidate generation failures with reasons, kept until the examiner retries (added M4).
CREATE TABLE delivery.snapshot_failures (
  attempt_id     uuid PRIMARY KEY REFERENCES delivery.exam_attempts(id) ON DELETE CASCADE,
  exam_id        uuid        NOT NULL,
  reason         text        NOT NULL,
  failures       int         NOT NULL DEFAULT 1,
  last_failed_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE delivery.system_checks (
  id                  uuid PRIMARY KEY,
  attempt_id          uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  passed              boolean     NOT NULL,
  results             jsonb       NOT NULL,
  browser             text,
  os                  text,
  bandwidth_kbps      int,
  rtt_ms              int,
  clock_offset_ms     int,
  baseline_object_key text,
  baseline_pose       jsonb,
  created_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_syscheck_attempt ON delivery.system_checks (attempt_id, created_at DESC);

CREATE TABLE delivery.consents (
  id              uuid PRIMARY KEY,
  attempt_id      uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  user_id         uuid        NOT NULL,
  consent_version text        NOT NULL,
  text_sha256     text        NOT NULL,
  decision        text        NOT NULL CHECK (decision IN ('ACCEPTED','DECLINED')),
  ip              inet,
  created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_consents_attempt ON delivery.consents (attempt_id, created_at DESC);

CREATE TABLE delivery.answers (
  attempt_id    uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  item_key      text        NOT NULL,
  paper_item_id uuid        NOT NULL,
  client_seq    bigint      NOT NULL CHECK (client_seq > 0),
  payload       jsonb       NOT NULL,
  answered      boolean     NOT NULL,
  updated_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (attempt_id, item_key)
);

CREATE TABLE delivery.answer_revisions (
  attempt_id  uuid        NOT NULL,
  item_key    text        NOT NULL,
  client_seq  bigint      NOT NULL,
  payload     jsonb       NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (attempt_id, item_key, client_seq, received_at)
) PARTITION BY RANGE (received_at);
CREATE TABLE delivery.answer_revisions_default PARTITION OF delivery.answer_revisions DEFAULT;
SELECT infra.ensure_range_partitions('delivery.answer_revisions', interval '1 month', 2);

CREATE TABLE delivery.late_answer_submissions (
  id          uuid PRIMARY KEY,
  attempt_id  uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  item_key    text        NOT NULL,
  client_seq  bigint      NOT NULL,
  payload     jsonb       NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  decision    text        NOT NULL DEFAULT 'PENDING' CHECK (decision IN ('PENDING','ACCEPTED','IGNORED')),
  decided_by  uuid,
  decided_at  timestamptz
);
CREATE INDEX ix_late_pending ON delivery.late_answer_submissions (attempt_id) WHERE decision = 'PENDING';

CREATE TABLE delivery.attempt_time_adjustments (
  id         uuid PRIMARY KEY,
  attempt_id uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  kind       text        NOT NULL CHECK (kind IN ('PAUSE','RESUME','AUTO_RESUME','EXTEND','ACCOMMODATION')),
  seconds    int         NOT NULL DEFAULT 0,
  reason     text,
  actor_id   uuid,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_time_adj_attempt ON delivery.attempt_time_adjustments (attempt_id, created_at);

CREATE TABLE delivery.item_scores (
  attempt_id   uuid         NOT NULL REFERENCES delivery.exam_attempts(id),
  item_key     text         NOT NULL,
  status       text         NOT NULL CHECK (status IN ('PENDING','SCORED','EVALUATION_FAILED')),
  awarded      numeric(8,2),
  max_marks    numeric(8,2) NOT NULL,
  explanation  text,
  override_id  uuid,
  graded_at    timestamptz,
  PRIMARY KEY (attempt_id, item_key)
);
CREATE INDEX ix_item_scores_pending ON delivery.item_scores (attempt_id) WHERE status <> 'SCORED';

CREATE TABLE delivery.score_history (
  id         uuid PRIMARY KEY,
  attempt_id uuid         NOT NULL REFERENCES delivery.exam_attempts(id),
  old_total  numeric(8,2),
  new_total  numeric(8,2) NOT NULL,
  reason     text         NOT NULL,
  actor_id   uuid,
  created_at timestamptz  NOT NULL DEFAULT now()
);

-- ============ proctoring ============
CREATE TABLE proctoring.risk_flags (
  id               uuid PRIMARY KEY,
  attempt_id       uuid        NOT NULL,
  exam_id          uuid        NOT NULL,
  code             text        NOT NULL,
  severity         text        NOT NULL CHECK (severity IN ('INFO','LOW','MEDIUM','HIGH','CRITICAL')),
  weight           smallint    NOT NULL,
  source           text        NOT NULL CHECK (source IN ('CLIENT','SERVER','REVIEWER','POST_EXAM')),
  batch_id         uuid,
  client_seq       int,
  client_time      timestamptz,
  received_at      timestamptz NOT NULL DEFAULT now(),
  duration_ms      int         NOT NULL DEFAULT 0,
  occurrences      int         NOT NULL DEFAULT 1,
  details          jsonb       NOT NULL DEFAULT '{}'::jsonb,
  evidence_missing boolean     NOT NULL DEFAULT false,
  dismissed        boolean     NOT NULL DEFAULT false,
  dismissed_by     uuid,
  dismissed_reason text,
  UNIQUE NULLS DISTINCT (attempt_id, batch_id, client_seq)
);
CREATE INDEX ix_flags_attempt_time ON proctoring.risk_flags (attempt_id, received_at);
CREATE INDEX ix_flags_exam_code    ON proctoring.risk_flags (exam_id, code, received_at);

CREATE TABLE proctoring.evidence_objects (
  id          uuid PRIMARY KEY,
  attempt_id  uuid        NOT NULL,
  exam_id     uuid        NOT NULL,
  flag_id     uuid REFERENCES proctoring.risk_flags(id),
  kind        text        NOT NULL CHECK (kind IN ('WEBCAM','SCREEN','BASELINE','MANUAL_CAPTURE')),
  object_key  text        NOT NULL UNIQUE,
  size_bytes  int         NOT NULL CHECK (size_bytes <= 512000),
  uploaded_at timestamptz NOT NULL DEFAULT now(),
  purge_after timestamptz,
  purged_at   timestamptz
);
CREATE INDEX ix_evidence_purge   ON proctoring.evidence_objects (purge_after) WHERE purged_at IS NULL;
CREATE INDEX ix_evidence_attempt ON proctoring.evidence_objects (attempt_id);

CREATE TABLE proctoring.attempt_risk (
  attempt_id     uuid PRIMARY KEY,
  exam_id        uuid        NOT NULL,
  score          int         NOT NULL DEFAULT 0,
  band           text        NOT NULL DEFAULT 'LOW' CHECK (band IN ('LOW','MEDIUM','HIGH')),
  critical_count int         NOT NULL DEFAULT 0,
  updated_at     timestamptz NOT NULL DEFAULT now(),
  version        bigint      NOT NULL DEFAULT 0
);
CREATE INDEX ix_risk_exam_band ON proctoring.attempt_risk (exam_id, band, score DESC);

CREATE TABLE proctoring.review_cases (
  id               uuid PRIMARY KEY,
  attempt_id       uuid        NOT NULL UNIQUE,
  exam_id          uuid        NOT NULL,
  status           text        NOT NULL CHECK (status IN ('OPEN','IN_REVIEW','RESOLVED')),
  band             text        NOT NULL CHECK (band IN ('LOW','MEDIUM','HIGH')),
  flag_count       int         NOT NULL DEFAULT 0,
  submitted_at     timestamptz,
  claimed_by       uuid,
  claimed_at       timestamptz,
  last_activity_at timestamptz,
  escalated        boolean     NOT NULL DEFAULT false,
  outcome          text        CHECK (outcome IN ('CLEARED','WARNING_RECORDED','INVALIDATED')),
  outcome_note     text,
  resolved_by      uuid,
  resolved_at      timestamptz,
  created_at       timestamptz NOT NULL DEFAULT now(),
  version          bigint      NOT NULL DEFAULT 0,
  CHECK ((status = 'RESOLVED') = (outcome IS NOT NULL))
);
CREATE INDEX ix_review_queue ON proctoring.review_cases (exam_id, status, band DESC, flag_count DESC, submitted_at);
CREATE INDEX ix_review_claimed ON proctoring.review_cases (claimed_by, last_activity_at) WHERE status = 'IN_REVIEW';

CREATE TABLE proctoring.review_notes (
  id         uuid PRIMARY KEY,
  case_id    uuid        NOT NULL REFERENCES proctoring.review_cases(id),
  author_id  uuid        NOT NULL,
  kind       text        NOT NULL CHECK (kind IN ('NOTE','PROCTOR_NOTE','ESCALATION','LATE_ANSWER_DECISION')),
  body       text        NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE proctoring.proctor_messages (
  id          uuid PRIMARY KEY,
  attempt_id  uuid        NOT NULL,
  exam_id     uuid        NOT NULL,
  author_id   uuid        NOT NULL,
  direction   text        NOT NULL CHECK (direction IN ('PROCTOR_TO_CANDIDATE','CANDIDATE_TO_PROCTOR')),
  kind        text        NOT NULL CHECK (kind IN ('WARN','MESSAGE','RAISE_HAND')),
  body        text        NOT NULL CHECK (char_length(body) <= 500),
  acked_at    timestamptz,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_msgs_exam_open ON proctoring.proctor_messages (exam_id, created_at) WHERE kind = 'RAISE_HAND' AND acked_at IS NULL;

-- ============ execution ============
CREATE TABLE execution.code_submissions (
  id            uuid PRIMARY KEY,
  attempt_id    uuid         NOT NULL,
  item_key      text         NOT NULL,
  question_id   uuid         NOT NULL,
  language      text         NOT NULL CHECK (language IN ('JAVA_21','PYTHON_3','CPP_17','JAVASCRIPT_NODE')),
  source        text         NOT NULL CHECK (octet_length(source) <= 65536),
  source_sha256 text         NOT NULL,
  kind          text         NOT NULL CHECK (kind IN ('SUBMIT','FINAL')),
  status        text         NOT NULL CHECK (status IN ('QUEUED','RUNNING','COMPLETED','EVALUATION_FAILED')),
  compiled      boolean,
  passed_weight numeric(8,2),
  total_weight  numeric(8,2),
  verdict       text,
  results       jsonb,
  tries         int          NOT NULL DEFAULT 0,
  created_at    timestamptz  NOT NULL DEFAULT now(),
  completed_at  timestamptz
);
CREATE INDEX ix_subs_item   ON execution.code_submissions (attempt_id, item_key, created_at DESC);
CREATE INDEX ix_subs_failed ON execution.code_submissions (status) WHERE status = 'EVALUATION_FAILED';

CREATE TABLE execution.code_telemetry_batches (
  attempt_id  uuid        NOT NULL,
  item_key    text        NOT NULL,
  batch_seq   int         NOT NULL,
  events      jsonb       NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (attempt_id, item_key, batch_seq, received_at)
) PARTITION BY RANGE (received_at);
CREATE TABLE execution.code_telemetry_batches_default PARTITION OF execution.code_telemetry_batches DEFAULT;
SELECT infra.ensure_range_partitions('execution.code_telemetry_batches', interval '1 month', 2);

CREATE TABLE execution.code_source_snapshots (
  attempt_id uuid        NOT NULL,
  item_key   text        NOT NULL,
  taken_at   timestamptz NOT NULL,
  language   text        NOT NULL,
  source     text        NOT NULL CHECK (octet_length(source) <= 65536),
  PRIMARY KEY (attempt_id, item_key, taken_at)
);

CREATE TABLE execution.similarity_runs (
  id                uuid PRIMARY KEY,
  exam_id           uuid        NOT NULL,
  question_id       uuid        NOT NULL,
  language          text        NOT NULL,
  status            text        NOT NULL CHECK (status IN ('SCHEDULED','RUNNING','COMPLETED','FAILED')),
  threshold_pct     numeric(5,2) NOT NULL DEFAULT 70,
  report_object_key text,
  started_at        timestamptz,
  completed_at      timestamptz,
  UNIQUE (exam_id, question_id, language)
);
CREATE TABLE execution.similarity_pairs (
  id             uuid PRIMARY KEY,
  run_id         uuid         NOT NULL REFERENCES execution.similarity_runs(id),
  attempt_a      uuid         NOT NULL,
  attempt_b      uuid         NOT NULL,
  similarity_pct numeric(5,2) NOT NULL,
  created_at     timestamptz  NOT NULL DEFAULT now(),
  CHECK (attempt_a < attempt_b),
  UNIQUE (run_id, attempt_a, attempt_b)
);

-- ============ audit ============
-- (M8) No sequence object: gapless seq numbers come from chain_head, which is locked per append.
CREATE TABLE audit.audit_logs (
  seq          bigint      NOT NULL,
  event_id     uuid        NOT NULL,
  occurred_at  timestamptz NOT NULL,
  recorded_at  timestamptz NOT NULL DEFAULT now(),
  actor_id     uuid,
  actor_role   text,
  action       text        NOT NULL,
  target_type  text        NOT NULL,
  target_id    uuid,
  exam_id      uuid,
  attempt_id   uuid,
  ip           inet,
  reason       text,
  details      jsonb       NOT NULL DEFAULT '{}'::jsonb,
  prev_hash    bytea       NOT NULL,
  hash         bytea       NOT NULL,
  PRIMARY KEY (seq, recorded_at)
) PARTITION BY RANGE (recorded_at);
CREATE TABLE audit.audit_logs_default PARTITION OF audit.audit_logs DEFAULT;
SELECT infra.ensure_range_partitions('audit.audit_logs', interval '1 month', 2);
CREATE INDEX ix_audit_target  ON audit.audit_logs (target_type, target_id, recorded_at);
CREATE INDEX ix_audit_exam    ON audit.audit_logs (exam_id, recorded_at) WHERE exam_id IS NOT NULL;
CREATE INDEX ix_audit_actor   ON audit.audit_logs (actor_id, recorded_at);
CREATE INDEX ix_audit_action  ON audit.audit_logs (action, recorded_at);

CREATE TABLE audit.chain_head (
  id        smallint PRIMARY KEY CHECK (id = 1),
  last_seq  bigint NOT NULL,
  last_hash bytea  NOT NULL
);
INSERT INTO audit.chain_head VALUES (1, 0, decode(repeat('00', 32), 'hex'));

CREATE FUNCTION audit.forbid_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'audit.audit_logs is append-only'; END $$;
CREATE TRIGGER trg_audit_immutable BEFORE UPDATE OR DELETE ON audit.audit_logs
  FOR EACH ROW EXECUTE FUNCTION audit.forbid_mutation();
```

Hash chain:
```
hash = SHA-256(prev_hash || canonical_json(seq, event_id, occurred_at, actor_id, action, target_type, target_id, exam_id, attempt_id, reason, details))
```
The audit writer (one consumer, one partition) does the following in one transaction: `SELECT … FROM audit.chain_head FOR UPDATE`, insert the row, then update the head. `ChainVerifier` walks rows by `seq`, recomputes each hash and reports the first mismatch.

Partition maintenance (`PartitionMaintenanceJob`, leader, daily 02:10 IST):
- Run `ensure_range_partitions` for all four partitioned tables.
- Drop `outbox_events` daily partitions older than 3 days, only if `count(*) WHERE published_at IS NULL = 0`.
- `answer_revisions` and `code_telemetry_batches`: detach partitions older than 12 months.
- `audit_logs`: detach and archive (pg_dump to MinIO `reports/audit-archive/`) partitions older than 36 months. Audit rows are never row-deleted.
- Alert if any `*_default` partition is non-empty.

### 5.3 Redis keyspace

| Key / channel | Type | Owner | Value | TTL / lifecycle | Purpose |
|---|---|---|---|---|---|
| `snap:{attemptId}` | String (JSON) | delivery | Paper snapshot (IDs, order, permutations, rules; no content) | `hardCloseAt + maxExtension + 2h − now` | T0 start + section fetch without PG |
| `qv:{questionVersionId}` | String (JSON) | delivery (cache of assessment view) | Student-safe question view (stem, options with stable IDs replaced at delivery time) | 24 h (immutable source) | Content cache shared across candidates |
| `attempt:lock:{attemptId}` | String | shared.coordination | sessionId | PX 60 000, renewed by heartbeat (Lua compare-and-pexpire); released by Lua compare-and-del | Single-session lock (PRD:AUTH-6) |
| `hb:attempts` | ZSET | delivery/proctoring | member attemptId, score lastHeartbeatMillis | member removed on terminal state | HEARTBEAT_LOST detection |
| `hb:tracker` | ZSET | proctoring | member attemptId, score lastTrackerFrameMillis | removed on terminal | TRACKER_SILENT detection |
| `rl:{policy}:{subject}` | Bucket4j state | shared.ratelimit | token bucket | auto-expire after refill period | Rate limits (Section 6.4) |
| `runcount:{attemptId}:{itemKey}` | String counter | execution | Runs used | expire at attempt hard close | Max 40 Runs/question |
| `subcount:{attemptId}:{itemKey}` | String counter | execution | Submits used | same | Max 10 Submits/question |
| `run:{runId}` | Hash | execution | status, verdict, stdout/stderr (truncated 64 KB), time, memory | 15 min | Run results (never in PG) |
| `judge0:leases:run` / `judge0:leases:submit` | ZSET | shared.coordination | member leaseId, score expiryMillis | leases expire 120 s; Lua acquire removes expired then checks `ZCARD < permits` | Global Judge0 concurrency cap |
| `risk:{attemptId}` | Hash | proctoring | score, band, lastFlagCode, lastFlagAt | attempt hard close + 1 d | Live tiles |
| `live:exam:{examId}` | Hash | proctoring | SFU identity (`c:{attemptId}`, `s:{userId}`) → presence JSON `{connected, camera, screen, changedAt}`; state and risk are read from PostgreSQL | effective close (hard close + max extra time) + 1 d, set on write | Live grid initial load, unattended detection (LIV-8) |
| `user:tva:{userId}` | String | identity | tokensValidAfter epoch millis (compared with `iat_ms`) | 1 h (falls back to PG) | Fast access-token revocation check |
| `shedlock:examplatform:{name}` | String | shared.coordination | lock holder | job-specific lockAtMostFor | Leader jobs (relay, schedulers) |
| `idem:{userId}:{key}` | String | shared.web | in-progress marker | 60 s | Concurrent duplicate request guard (result stored in PG) |
| `ws:fanout` | Pub/Sub channel | shared.messaging | `{destination, userId?, payload}` | — | Cross-node STOMP delivery |

Redis persistence: AOF `everysec`. Loss tolerance:
- Caches rebuild from PostgreSQL.
- Locks expire, and the recovery path is takeover.
- Heartbeat ZSETs refill within 15 s. `HeartbeatMonitor` waits 60 s after a Redis restart before flagging (startup grace).
- Rate limits reset.

### 5.4 Kafka topics

Broker defaults: `auto.create.topics.enable=false`, `min.insync.replicas=2` (prod), RF=3 (prod) / 1 (dev), `compression.type=zstd`. Producer: `acks=all`, `enable.idempotence=true`, `max.in.flight.requests.per.connection=5`, linger 5 ms. Consumers: per-record ack after the listener returns (i.e. after its DB transaction commits), `isolation.level=read_committed`, `max.poll.records=50`, and an `ErrorHandlingDeserializer` wrapping the JSON deserializer.

| Topic | Key | Partitions | Retention | Producer | Consumer groups (concurrency per instance) | Notes |
|---|---|---|---|---|---|---|
| `exam.lifecycle` | examId | 3 | 30 d | delivery (outbox) | execution-similarity (1), proctoring-retention (1) | OPENED, CLOSED, RESULTS_RELEASED, CANCELLED, ARCHIVED |
| `exam.attempt.lifecycle` | attemptId | 12 | 7 d | delivery (outbox) | delivery-grading (3), execution-final-eval (3), proctoring-live (3), delivery-notifier (3), identity-session-revoker (1, AUTH-7) | Per-attempt order guaranteed |
| `proctoring.telemetry.flagged` | attemptId | 12 | 7 d | proctoring (outbox); delivery for server flags DEVICE_CHANGE, LATE_SYNC_REJECTED (outbox, M5); identity for ACCOUNT_DEACTIVATED (outbox, M6) | proctoring-review-indexer (3), proctoring-alerts (3) | Debounced flags incl. server-sourced |
| `proctoring.review.lifecycle` | attemptId | 6 | 30 d | proctoring (outbox) | delivery-review-holds (2) | OPENED, BAND_CHANGED, RESOLVED, REOPENED |
| `code.run.requested` | attemptId | 6 | 1 h | execution (direct, no outbox) | execution-run-workers (2) | Ephemeral; dropped if > 60 s old at consume time |
| `code.submission.requested` | attemptId | 6 | 3 d | execution (outbox) | execution-submit-workers (3) | `@RetryableTopic` backoff 5 s/30 s/2 m/10 m → retry topics `code.submission.requested-retry-{n}` |
| `code.submission.dlq` | attemptId | 1 | 14 d | retry infra | execution-dlq-handler (1) | Marks EVALUATION_FAILED, alerts examiner |
| `code.evaluation.completed` | attemptId | 6 | 7 d | execution (outbox) | delivery-code-grading (2), execution-verdict-notifier (2) | `final` flag distinguishes interim vs scored |
| `code.similarity.detected` | examId | 3 | 30 d | execution (outbox) | proctoring-similarity (1) | One event per pair |
| `audit.trail.immutable` | aggregateId | 1 | 30 d | all modules (outbox) | audit-writer (1) | Single partition for total order (AD-11). PostgreSQL holds the permanent copy. |
| `identity.privacy.erasure` | userId | 3 | 30 d | identity and proctoring (outbox) | identity-erasure-tracker (1), proctoring-erasure (1) | `PrivacyRequestEvent` REQUESTED → DEFERRED/COMPLETED (AD-23) |

Message format: JSON `EventEnvelope`. Header `type` carries the event type and `schemaVersion` is an integer. W3C `traceparent` is propagated. Evolution rule: only additive fields within a version, and consumers ignore unknown fields. A breaking change means a new type name with dual-publish for one release.

Effective Judge0 concurrency = `min(Σ consumer threads, semaphore permits)`, which equals the semaphore permits by design (AD-4).

---

## 6. REST & STOMP Contracts, Security Flow, Docker Compose

### 6.1 Conventions
- Base path is `/api`. JSON uses camelCase. Errors are RFC 9457 `application/problem+json` with `type`, `title`, `status`, `detail`, `code` (stable machine code) and `currentState` (on 409).
- State-changing endpoints require the `X-CSRF-Token` header (double-submit cookie `XSRF-TOKEN`).
- Proctor/admin commands and Submit accept `Idempotency-Key`. A replay returns the stored response (`infra.idempotency_keys`, 24 h).
- Pagination is cursor-based: `?cursor=&limit=` (max 100).

### 6.2 Endpoints

**identity**

| Method & path | Roles | Notes |
|---|---|---|
| GET `/api/auth/csrf` | public | 204; issues the `XSRF-TOKEN` cookie before the first state-changing call (added M2) |
| POST `/api/auth/login` | public | Sets `access_token` (15 min) + `refresh_token` (8 h, path `/api/auth`) cookies; rate-limited |
| POST `/api/auth/refresh` | cookie | Rotates refresh token; reuse of a rotated token revokes the whole family |
| POST `/api/auth/logout` | any | Revokes family, clears cookies |
| POST `/api/auth/password/reset-request` · `/password/reset` · `/invite/accept` | public | Single-use action tokens |
| GET `/api/me` | any | Profile, role, accommodations defaults, personal details, `googleLinked`, `hasPassword` |
| PUT `/api/me/personal-details` | any | `{gender, genderSelfDescribed, contactNumber, college}`, all optional (PRD USR-6); audited by field name only |
| POST `/api/auth/signup` | public | `{fullName, email, password}` → STUDENT, signed in (cookies as login); 409 `EMAIL_TAKEN`; `login:ip` limit (AUTH-8) |
| GET `/api/auth/providers` | public | `{password: true, google: bool}` |
| GET `/api/auth/google/start?next=` · GET `/api/auth/google/callback` | public | Redirects to Google / back into the app; failures go to `/login?error=<code>` (AUTH-9, AD-26) |
| POST `/api/admin/users` · PATCH `/api/admin/users/{id}` | ADMIN | Create / deactivate / role change (audited) |
| POST `/api/admin/users/import?mode=validate\|commit\|commitValid` | ADMIN | Multipart CSV; validate returns row errors |
| POST `/api/admin/cohorts` · PUT `/api/admin/cohorts/{id}/members` | ADMIN | |
| POST `/api/me/privacy-requests` · GET `/api/me/privacy-requests` | STUDENT | `{kind: EXPORT\|ERASURE}`; one open request per kind (409); status, deferral reason, due date |
| GET `/api/me/privacy-requests/{id}/download` | STUDENT (owner) | 5-minute presigned GET of the export JSON; audited (added in the privacy milestone) |
| GET `/api/admin/privacy-requests` | ADMIN | SLA view: open requests by due date (overdue flag), then the latest completed |
| GET `/api/admin/users?cursor=&limit=&role=&status=&q=` · GET `/api/admin/users/{id}` | ADMIN | Cursor-paginated list and detail (added M2) |
| POST `/api/admin/users/{id}/action-links` | ADMIN | `{purpose: INVITE | PASSWORD_RESET}` → `{url, expiresAt}`; in-app link generation (PRD USR-2), token in the URL fragment (added M2) |
| GET `/api/admin/cohorts` · GET `/api/admin/cohorts/{id}` | ADMIN | List with member counts; detail with members (added M2) |
| GET `/api/directory/cohorts` · GET `/api/directory/users?role=STUDENT\|PROCTOR&q&cursor&limit` | EXAMINER, ADMIN | Pickers for exam targeting and proctor assignment: `{id, fullName, externalId, role}` of ACTIVE/INVITED users only; `q` matches name or external ID, never email (added with the exam management UI) |

**assessment**

| Method & path | Roles | Notes |
|---|---|---|
| GET/POST `/api/banks` | EXAMINER | Every examiner can read every bank and use it in pools (shared library); only the owner adds or changes its questions. GET `/api/banks/{id}` and GET `/api/banks/{id}/questions?status=&type=&tag=&currentOnly=&q=&cursor=&limit=` added in M3 |
| POST `/api/banks/{bankId}/questions` | EXAMINER | Body: `{stem, difficulty, tags, defaultMarks, payload:{kind,…}}` → DRAFT v1 |
| PUT `/api/questions/{id}` | EXAMINER | DRAFT only (409 otherwise) |
| POST `/api/questions/{id}/publish` | EXAMINER | Runs validator; flips `is_current` |
| POST `/api/questions/lineage/{lineageId}/drafts` | EXAMINER | Next draft version |
| POST `/api/questions/{id}/archive` | EXAMINER | |
| PUT `/api/questions/{id}/hidden-tests` | EXAMINER | CODE drafts only |
| GET `/api/questions/{id}/preview?seed=` | EXAMINER | Candidate rendering incl. shuffle |
| GET `/api/questions/{id}` · GET `/api/questions/lineage/{lineageId}` | EXAMINER | Version detail and history (added M3) |
| POST `/api/banks/{id}/import` · GET `/api/banks/{id}/export` | EXAMINER | JSON, validated per item |
| POST `/api/papers` · PUT `/api/papers/{id}` · POST `/api/papers/{id}/validate` | EXAMINER | Pool sufficiency report . Papers are visible to their owner only (others get 404); GET `/api/papers` and GET `/api/papers/{id}` added in M3 |

**delivery**

| Method & path | Roles | Notes |
|---|---|---|
| POST `/api/exams` · PUT `/api/exams/{id}` | EXAMINER | DRAFT only |
| GET `/api/exams` · GET `/api/exams/{id}` · GET `/api/exams/{id}/candidates` · GET `/api/exams/{id}/proctors` | EXAMINER (owners), ADMIN for detail/candidates/proctors | Owned exams, detail, materialized candidates with accommodations and attempt state, assignments with `proctorName` (added M4) |
| PUT `/api/exams/{id}/owners` | EXAMINER (owner) | `{coOwnerIds}`: co-owners share "own exams" rights; the creator always stays an owner (added M4) |
| POST `/api/exams/{id}/publish` · `/unpublish` · `/cancel` · `/archive` | EXAMINER | Publish freezes paper, materializes candidates |
| PUT `/api/exams/{id}/candidates/{userId}/accommodation` | EXAMINER, ADMIN | Mid-attempt: extra-time increases only |
| PUT `/api/exams/{id}/proctors` | EXAMINER, ADMIN | Assignments |
| GET `/api/exams/{id}/snapshot-job` · POST `/api/exams/{id}/snapshot-job/retry` | EXAMINER | |
| GET `/api/exams/{id}/dashboard` · GET `/api/exams/{id}/results.csv?includeInvalidated=` | EXAMINER (owners), ADMIN | |
| GET `/api/exams/{id}/late-answers` · GET `/api/exams/{id}/attempts/{attemptId}/score-history` | EXAMINER (owners), ADMIN | SAV-5 review list; GRD-6 history (added M7) |
| POST `/api/exams/{id}/regrades` | EXAMINER | `{paperItemId, questionId, payloadOverride?, ruleOverride?, reason}` → 202 |
| POST `/api/exams/{id}/release` | EXAMINER | MANUAL mode |
| POST `/api/attempts/{id}/late-answers/{lateId}/decision` | EXAMINER | ACCEPTED triggers regrade of item |
| GET `/api/me/exams` | STUDENT | Upcoming/active/completed with requirements |
| GET `/api/attempts/{id}/system-check/config` | STUDENT | |
| POST `/api/attempts/{id}/baseline/presign` | STUDENT | |
| POST `/api/attempts/{id}/consent` | STUDENT | |
| GET `/api/attempts/{id}/system-check/config` (additions) | STUDENT | also returns `declaration` (SYS-4), the exam's `instructions` and `sections` `[{ordinal, title, questions}]` from the candidate's snapshot (SYS-5) |
| POST `/api/attempts/{id}/declaration` | STUDENT | `{version}`; audited as HONESTY_DECLARED with the text's SHA-256 (PRD SYS-4) |
| POST `/api/attempts/{id}/system-check` | STUDENT | → READY |
| POST `/api/attempts/{id}/start` | STUDENT | `{accessCode?}` → state + current section. On a running attempt it resumes (same session) or takes over after the lock lapsed (DEVICE_CHANGE) (M5) |
| GET `/api/attempts/{id}/state` | STUDENT | Rehydrate: state, deadlines, acked answers + seqs, current section |
| GET `/api/attempts/{id}/sections/{ordinal}` | STUDENT | Only current or locked (read-only) sections |
| POST `/api/attempts/{id}/sections/{ordinal}/leave` | STUDENT | Locks section, opens next |
| PUT `/api/attempts/{id}/answers/{itemKey}` | STUDENT | `{clientSeq, payload}` → `{ackedSeq}` |
| POST `/api/attempts/{id}/submit` | STUDENT | Idempotent; returns receipt |
| GET `/api/me/results/{attemptId}` | STUDENT | Per visibility |
| POST `/api/proctor/attempts/{id}/pause` · `/resume` · `/extend` · `/terminate` | PROCTOR (assigned), ADMIN | `Idempotency-Key`; `{reason, minutes?}`; 409 on race |
| POST `/api/admin/attempts/{id}/lock/release` | PROCTOR (assigned), ADMIN | Force-release session lock |

**proctoring**

| Method & path | Roles | Notes |
|---|---|---|
| POST `/api/attempts/{id}/evidence/presign` | STUDENT | `{kinds}` → URLs (rate-limited) |
| POST `/api/attempts/{id}/telemetry` | STUDENT | `{batchId, flags[]}` → 202; idempotent per (batchId, seq) |
| POST `/api/attempts/{id}/raise-hand` | STUDENT | `{text}` (≤ 200) on a running LIVE_PROCTORING attempt; one open hand per attempt (409 `currentState: RAISED`) |
| GET `/api/attempts/{id}/messages` · POST `/api/attempts/{id}/messages/{messageId}/ack` | STUDENT (owner) | Unacknowledged warnings/messages (shown again after a reload); acknowledging a warning is audited (added in live proctoring 2) |
| POST `/api/attempts/{id}/livekit-token` | STUDENT | Own running attempt of a LIVE_PROCTORING exam: `{url, token, room, identity, expiresAt}`, publish-only (camera, screen_share), no subscribe; 409 when not running, 503 when LiveKit is not configured |
| GET `/api/proctor/exams` | PROCTOR, ADMIN | Live-proctored exams in SCHEDULED/OPEN (assigned ones for a proctor) (added in live proctoring 1) |
| GET `/api/proctor/exams/{examId}/live` | PROCTOR (assigned), ADMIN | Initial grid: tiles (candidate, name, external ID, attempt, state, band, score, last flag, SFU presence, covering proctors) and staff presence |
| POST `/api/proctor/exams/{examId}/livekit-token` | PROCTOR (assigned), ADMIN | Hidden, subscribe-only grant; audited as LIVE_MONITORING_STARTED |
| POST `/api/proctor/attempts/{id}/warn` · `/message` · `/notes` | PROCTOR (assigned to the candidate), ADMIN | `{text}`. Warn (≤ 500) must be acknowledged and raises PROCTOR_WARNING; Message (≤ 500) does not flag and closes an open raised hand; Notes go to the review case (opened if needed). `Idempotency-Key` honoured |
| POST `/api/proctor/attempts/{id}/capture` · POST `/api/proctor/attempts/{id}/evidence` | PROCTOR (assigned), ADMIN | AD-22: `{feeds: [webcam, screen]}` → presigned POST policies (rate limit `presign`); then `{keys}` → registered MANUAL_CAPTURE evidence (idempotent per key) |
| GET `/api/proctor/exams/{examId}/hands` · POST `/api/proctor/hands/{messageId}/dismiss` | PROCTOR (assigned), ADMIN | Open raised hands of the caller's candidates; dismiss closes one (audited) |
| GET `/api/review/attempts/{attemptId}/evidence` | PROCTOR (assigned), EXAMINER (owner), ADMIN | Evidence list of the attempt (added in live proctoring 2) |
| GET `/api/review/cases?examId=&status=&band=&code=&assignee=` | PROCTOR, EXAMINER, ADMIN | Queue (sorted per PRD:REV-2) |
| GET `/api/review/cases/{id}` | same | Timeline, flags, evidence refs, replay links |
| POST `/api/review/cases/{id}/notes` · POST `/api/review/attempts/{attemptId}/case` | reviewers · EXAMINER (owner), ADMIN | Notes; REV-1 manual case (added M8) |
| GET `/api/exams/{examId}/flag-summary` | PROCTOR (assigned), EXAMINER (owner), ADMIN | RES-3 flag counts per code, cases per status, attempts per band (added M8) |
| POST `/api/review/cases/{id}/claim` · `/release` · `/resolve` · `/reopen` | per PRD:REV-5 | `resolve {outcome, note}` |
| POST `/api/review/flags/{flagId}/dismiss` | reviewers | `{reason}` |
| GET `/api/evidence/{id}/url` | reviewers | 5-min presigned GET; audited |
| POST `/internal/livekit/webhook` | LiveKit (signature) | participant_joined/left, track_published/unpublished. No cookie auth and exempt from CSRF (`/internal/**`); the HS256 JWT in `Authorization` (issuer = API key, `sha256` = body hash) is verified first, anything else gets 401 |

**execution**

| Method & path | Roles | Notes |
|---|---|---|
| POST `/api/attempts/{id}/code/{itemKey}/runs` | STUDENT | `{language, source, stdin?}` → 202 `{runId}` |
| GET `/api/code/runs/{runId}` | STUDENT (owner) | Poll fallback if WS down |
| POST `/api/attempts/{id}/code/{itemKey}/submissions` | STUDENT | → 202 `{submissionId}` |
| GET `/api/attempts/{id}/code/{itemKey}/submissions` | STUDENT | History (verdicts only) |
| POST `/api/attempts/{id}/code/{itemKey}/telemetry` | STUDENT | `{batchSeq, events[], snapshot?}` |
| GET `/api/review/attempts/{id}/code/{itemKey}/replay` | reviewers | Snapshots + events stream |
| GET `/api/exams/{id}/similarity` | EXAMINER | Pairs + report link |
| POST `/api/admin/code/dlq/redrive?examId=` | ADMIN | Re-queue EVALUATION_FAILED submissions after Judge0 recovery |

**audit**

| Method & path | Roles | Notes |
|---|---|---|
| GET `/api/admin/audit?examId=&actorId=&action=&from=&to=` | ADMIN (EXAMINER for own exams) | |
| POST `/api/admin/audit/verify` | ADMIN | Chain verification report |

### 6.3 STOMP contract

The endpoint is `wss://{host}/ws` (native WebSocket, no SockJS). Application prefix `/app`, broker prefixes `/topic` and `/queue`, user prefix `/user`. Heartbeats are 10 s/10 s.

| Direction | Destination | Who | Payload |
|---|---|---|---|
| SEND | `/app/attempts/{id}/heartbeat` | STUDENT (owner) | `{clientInstanceId, seq, clientTime, fullscreen, visible, isExtended, media:{camera, screen}, tracker:{framesProcessed, fps}}` |
| SUBSCRIBE | `/user/queue/heartbeat-ack` | STUDENT | `{clientInstanceId, seq, sessionValid, serverTime, state, deadline, sectionDeadline, currentSection}` (echo fields added M5: user queues reach every tab) |
| SUBSCRIBE | `/user/queue/attempt-events` | STUDENT | `{type: PAUSED\|RESUMED\|TIME_UPDATED\|WARNED\|MESSAGE\|TERMINATED\|AUTO_SUBMITTED\|SESSION_REVOKED, …}`; WARNED and MESSAGE carry `{messageId, body, at}` |
| SUBSCRIBE | `/user/queue/code-results` | STUDENT | `{runId\|submissionId, status, verdict, …}` |
| SUBSCRIBE | `/topic/exams/{examId}/live` | PROCTOR (assigned), ADMIN | Tile deltas |
| SUBSCRIBE | `/topic/exams/{examId}/alerts` | same | `{type: FLAG\|AUTO_RESUMED, attemptId, code, severity, at}`: FLAG for severity MEDIUM and above (`proctoring-alerts`), AUTO_RESUMED when a pause ran out (LIV-4) |
| SUBSCRIBE | `/topic/exams/{examId}/hands` | same | `{type: RAISED\|CLEARED, messageId, attemptId, body, at}` |
| SUBSCRIBE | `/user/queue/proctor-notices` | PROCTOR | Escalations (reserved). Auto-resume notices use the exam alerts topic since live proctoring 2 |

Authorization:
- `StompAuthInterceptor` authenticates `CONNECT` from the handshake cookie.
- On `SUBSCRIBE` and `SEND`, it checks role and assignment. Proctor topics call `ExamQueryFacade.isAssignedProctor`. Students may only send to their own attempt.
- The handshake enforces an `Origin` allow-list (CSRF equivalent for WebSockets).

Fan-out:
- Every server-originated push goes through `WsFanout.publish(destination, userId?, payload)`, which publishes to Redis `ws:fanout`.
- Each node's `WsFanoutListener` calls `SimpMessagingTemplate.convertAndSend[ToUser]` locally. Nodes without matching sessions deliver nothing.

### 6.4 Security flow

1. Login sets the `access_token` (JWT, ES256, claims `sub`, `role`, `iat`, `iat_ms`, `exp`, `sid`; `iat_ms` is the millisecond issue time used for revocation checks because `iat` only has seconds precision) and `refresh_token` (opaque random, stored hashed) cookies, both `HttpOnly; Secure; SameSite=Strict`, plus a readable `XSRF-TOKEN` cookie.
2. `CookieJwtAuthFilter` validates the signature and expiry, and rejects the token if `iat < tokensValidAfter` (Redis `user:tva`, falling back to PG). It then builds a `CurrentUser`.
3. A 401 with code `TOKEN_EXPIRED` triggers the SPA's single-flight refresh, then a retry.
4. Refresh rotation uses reuse detection: presenting a revoked token revokes its family.
5. The WebSocket handshake carries cookies (same origin). Expiry mid-connection is checked at each SEND. The client reconnects after refresh.
6. Attempt-bound actions also check `attempt:lock` ownership (`sid` = sessionId). A mismatch returns 409 `SESSION_REVOKED`.
7. Content Security Policy:
   - `default-src 'self'`
   - `connect-src 'self' https://files.{domain} wss://live.{domain}`
   - `img-src 'self' blob: https://files.{domain}`
   - `worker-src 'self' blob:`
   - `script-src 'self' 'wasm-unsafe-eval'` (MediaPipe WASM)
   - `frame-ancestors 'none'`
8. DB roles:
   - `exam_owner` owns the schemas and runs Flyway.
   - `exam_app` has DML on all schemas except `audit.audit_logs` (INSERT/SELECT only), `audit.chain_head` (SELECT/UPDATE), and `infra.outbox_events` (INSERT/SELECT/UPDATE).
   - `exam_app` has no DDL rights. Partition maintenance runs through a `SECURITY DEFINER` function owned by `exam_owner`.

Rate-limit policies (Bucket4j):

| Policy | Subject | Limit |
|---|---|---|
| `login` | ip / email | 100 burst then 60/min per ip (raised in M9: a 300-candidate cohort behind one campus NAT signs in within 4 min); 5 per 15 min/email (then lockout). Also covers invite acceptance and password reset |
| `access-code` | attemptId | 5 per 5 min |
| `save` | attemptId | 10/s burst 20 |
| `telemetry` | attemptId | 1/s burst 5 |
| `presign` | attemptId | 6/min burst 3 |
| `run` | attemptId | 1 per 10 s |
| `submit` | attemptId+itemKey | 1 per 30 s |
| `api-default` | userId | 50/s |

Failure mode on Redis outage: fail-open for `save`, `telemetry` and `api-default`; fail-closed for `login`, `access-code`, `run`, `submit` and `presign`.

### 6.5 Docker Compose topology

```yaml
name: examplatform

x-app-env: &app-env
  SPRING_PROFILES_ACTIVE: docker
  SERVER_PORT: "8080"
  DB_URL: jdbc:postgresql://postgres:5432/exam
  DB_APP_USER: exam_app
  DB_APP_PASSWORD: ${DB_APP_PASSWORD}
  DB_OWNER_USER: exam_owner
  DB_OWNER_PASSWORD: ${DB_OWNER_PASSWORD}
  REDIS_HOST: redis
  REDIS_PORT: "6379"
  KAFKA_BOOTSTRAP_SERVERS: kafka:9092
  S3_INTERNAL_ENDPOINT: http://minio:9000
  S3_PUBLIC_ENDPOINT: https://files.exam.localhost
  S3_ACCESS_KEY: ${MINIO_APP_ACCESS_KEY}
  S3_SECRET_KEY: ${MINIO_APP_SECRET_KEY}
  S3_EVIDENCE_BUCKET: evidence
  S3_REPORTS_BUCKET: reports
  JUDGE0_URL: http://judge0-server:2358
  JUDGE0_AUTH_TOKEN: ${JUDGE0_AUTHN_TOKEN}
  JUDGE0_PERMITS_RUN: "2"
  JUDGE0_PERMITS_SUBMIT: "6"
  LIVEKIT_URL: http://livekit:7880
  LIVEKIT_PUBLIC_URL: wss://live.exam.localhost
  LIVEKIT_API_KEY: ${LIVEKIT_API_KEY}
  LIVEKIT_API_SECRET: ${LIVEKIT_API_SECRET}
  JWT_SIGNING_KEY_PEM: ${JWT_SIGNING_KEY_PEM}
  APP_PUBLIC_ORIGIN: https://exam.localhost
  TZ: UTC

services:
  proxy:
    image: caddy:2
    ports: ["80:80", "443:443"]
    volumes:
      - ./deploy/caddy/Caddyfile:/etc/caddy/Caddyfile:ro
      - ./frontend/dist:/srv/spa:ro
      - caddy-data:/data
    depends_on: [app]
    networks: [public, backend]

  app:
    build: ./backend
    environment: *app-env
    deploy:
      replicas: 2
      resources: { limits: { cpus: "4", memory: 8g } }
    healthcheck:
      test: ["CMD", "wget", "-qO-", "http://localhost:8080/actuator/health/readiness"]
      interval: 10s
      retries: 12
    depends_on:
      postgres: { condition: service_healthy }
      redis:    { condition: service_healthy }
      kafka:    { condition: service_healthy }
      minio-init: { condition: service_completed_successfully }
    networks: [backend, judge0, egress]

  postgres:
    image: postgres:16
    environment:
      POSTGRES_DB: exam
      POSTGRES_USER: postgres
      POSTGRES_PASSWORD: ${POSTGRES_SUPERUSER_PASSWORD}
      DB_APP_PASSWORD: ${DB_APP_PASSWORD}
      DB_OWNER_PASSWORD: ${DB_OWNER_PASSWORD}
      TZ: UTC
    command: ["postgres", "-c", "max_connections=200", "-c", "shared_buffers=1GB", "-c", "timezone=UTC"]
    volumes:
      - pg-data:/var/lib/postgresql/data
      - ./deploy/postgres/init:/docker-entrypoint-initdb.d:ro   # 00-roles.sh: creates exam_owner/exam_app, schemas, grants
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U postgres -d exam"]
      interval: 5s
      retries: 20
    networks: [backend]

  redis:
    image: redis:7.4
    command: ["redis-server", "--appendonly", "yes", "--appendfsync", "everysec", "--maxmemory", "1gb", "--maxmemory-policy", "noeviction"]
    volumes: [redis-data:/data]
    healthcheck:
      test: ["CMD", "redis-cli", "ping"]
      interval: 5s
      retries: 20
    networks: [backend]

  kafka:
    image: apache/kafka:4.1.0
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: PLAINTEXT://:9092,CONTROLLER://:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://kafka:9092
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@kafka:9093
      KAFKA_AUTO_CREATE_TOPICS_ENABLE: "false"
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_MIN_ISR: 1
      KAFKA_LOG_DIRS: /var/lib/kafka/data
    volumes: [kafka-data:/var/lib/kafka/data]
    healthcheck:
      test: ["CMD-SHELL", "/opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server localhost:9092 > /dev/null 2>&1"]
      interval: 10s
      retries: 20
    networks: [backend]

  minio:
    image: minio/minio:latest
    command: ["server", "/data", "--console-address", ":9001"]
    environment:
      MINIO_ROOT_USER: ${MINIO_ROOT_USER}
      MINIO_ROOT_PASSWORD: ${MINIO_ROOT_PASSWORD}
    volumes: [minio-data:/data]
    healthcheck:
      test: ["CMD", "mc", "ready", "local"]
      interval: 5s
      retries: 20
    networks: [backend]

  minio-init:
    image: minio/mc:latest
    depends_on:
      minio: { condition: service_healthy }
    environment:
      MINIO_ROOT_USER: ${MINIO_ROOT_USER}
      MINIO_ROOT_PASSWORD: ${MINIO_ROOT_PASSWORD}
      MINIO_APP_ACCESS_KEY: ${MINIO_APP_ACCESS_KEY}
      MINIO_APP_SECRET_KEY: ${MINIO_APP_SECRET_KEY}
    entrypoint: ["/bin/sh", "/init/minio-init.sh"]
    # minio-init.sh:
    #   mc alias set local http://minio:9000 $MINIO_ROOT_USER $MINIO_ROOT_PASSWORD
    #   mc mb -p local/evidence local/reports
    #   mc anonymous set none local/evidence local/reports
    #   mc ilm rule add --expire-days 200 local/evidence          # DPDP backstop (AD-13)
    #   mc ilm rule add --expire-days 400 --prefix jplag/ local/reports
    #   mc admin user add local $MINIO_APP_ACCESS_KEY $MINIO_APP_SECRET_KEY
    #   mc admin policy create local app-rw /init/app-policy.json   # s3:GetObject/PutObject/DeleteObject/ListBucket on both buckets
    #   mc admin policy attach local app-rw --user $MINIO_APP_ACCESS_KEY
    volumes: [./deploy/minio:/init:ro]
    networks: [backend]

  livekit:
    image: livekit/livekit-server:v1.13.10
    command: ["--config", "/etc/livekit.yaml"]
    volumes: [./deploy/livekit/livekit.yaml:/etc/livekit.yaml:ro]
    # livekit.yaml: port 7880; rtc.tcp_port 7881; rtc.port_range_start 50000; rtc.port_range_end 50100 (dev);
    #               keys {LIVEKIT_API_KEY: LIVEKIT_API_SECRET}; webhook.urls [http://app:8080/internal/livekit/webhook]
    ports: ["7881:7881", "50000-50100:50000-50100/udp"]
    profiles: ["live"]
    networks: [public, backend]

  judge0-server:
    image: judge0/judge0:1.13.1
    volumes: [./deploy/judge0/judge0.conf:/judge0.conf:ro]
    # judge0.conf (key settings):
    #   AUTHN_HEADER=X-Auth-Token  AUTHN_TOKEN=${JUDGE0_AUTHN_TOKEN}
    #   ENABLE_NETWORK=false  ALLOW_ENABLE_NETWORK=false
    #   ENABLE_CALLBACKS=false  ENABLE_WAIT_RESULT=false
    #   ENABLE_BATCHED_SUBMISSIONS=true  MAX_SUBMISSION_BATCH_SIZE=20
    #   CPU_TIME_LIMIT=2  MAX_CPU_TIME_LIMIT=10  MEMORY_LIMIT=262144  MAX_MEMORY_LIMIT=524288
    #   MAX_FILE_SIZE=1024  MAX_PROCESSES_AND_OR_THREADS=64  ENABLE_PER_PROCESS_AND_THREAD_TIME_LIMIT=false
    #   REDIS_HOST=judge0-redis  POSTGRES_HOST=judge0-db
    depends_on: [judge0-db, judge0-redis]
    profiles: ["code"]
    networks: [judge0]

  judge0-workers:
    image: judge0/judge0:1.13.1
    command: ["./scripts/workers"]
    privileged: true                       # required by isolate; host must support Judge0's cgroup requirements
    volumes: [./deploy/judge0/judge0.conf:/judge0.conf:ro]
    depends_on: [judge0-db, judge0-redis]
    profiles: ["code"]
    networks: [judge0]

  judge0-db:
    image: postgres:16
    environment:
      POSTGRES_DB: judge0
      POSTGRES_USER: judge0
      POSTGRES_PASSWORD: ${JUDGE0_DB_PASSWORD}
    volumes: [judge0-pg:/var/lib/postgresql/data]
    profiles: ["code"]
    networks: [judge0]

  judge0-redis:
    image: redis:7.4
    command: ["redis-server", "--requirepass", "${JUDGE0_REDIS_PASSWORD}"]
    profiles: ["code"]
    networks: [judge0]

  prometheus:
    image: prom/prometheus:latest
    volumes: [./deploy/observability/prometheus.yml:/etc/prometheus/prometheus.yml:ro]
    profiles: ["observability"]
    networks: [backend]

  grafana:
    image: grafana/grafana:latest
    ports: ["3000:3000"]
    volumes: [./deploy/observability/grafana:/etc/grafana/provisioning:ro]
    profiles: ["observability"]
    networks: [public, backend]

networks:
  public: {}
  backend:
    internal: true          # no internet egress for data stores
  judge0:
    internal: true          # sandbox network: no internet, no host route
  egress: {}                # app only: SMTP / outbound integrations

volumes:
  caddy-data: {}
  pg-data: {}
  redis-data: {}
  kafka-data: {}
  minio-data: {}
  judge0-pg: {}
```

Caddyfile (`deploy/caddy/Caddyfile`):

```
exam.localhost {
  tls internal
  encode zstd gzip
  @api path /api/* /ws /ws/* /internal/*
  handle @api {
    reverse_proxy app:8080 {
      lb_policy least_conn
      health_uri /actuator/health/readiness
    }
  }
  handle {
    root * /srv/spa
    try_files {path} /index.html
    file_server
  }
  header {
    Strict-Transport-Security "max-age=31536000"
    X-Content-Type-Options nosniff
    Referrer-Policy no-referrer
    Permissions-Policy "camera=(self), microphone=(), display-capture=(self), window-management=(self), fullscreen=(self)"
  }
}

files.exam.localhost {
  tls internal
  reverse_proxy minio:9000      # Host header preserved → presigned signatures validate (AD-13)
}

live.exam.localhost {
  tls internal
  reverse_proxy livekit:7880
}
```

`/internal/*` is reachable only from the backend network. Caddy answers 404 for `/internal/*` whatever the client address, and the LiveKit webhook calls `app:8080` directly. (A `remote_ip private_ranges` matcher was used until production readiness; behind a NAT or load balancer every client looks private.) The repository Caddyfile takes its host names and TLS mode from the environment (`APP_DOMAIN`, `FILES_DOMAIN`, `LIVE_DOMAIN`, `GRAFANA_DOMAIN`, `CADDY_TLS`), so the same file serves dev (`*.localhost`, internal CA) and production (ACME). The sketch above predates that.

Compose profiles:
- `docker compose up` runs the P1 core.
- `--profile code` adds Judge0 (P3).
- `--profile live` adds LiveKit (P4).
- `--profile observability` adds metrics, alerts, logs and traces (AD-25; pinned images in the repository `docker-compose.yml`, not the `latest` tags sketched above). Grafana is served through Caddy, never on a published port.
- Production adds `deploy/compose.prod.yml` (AD-24, `docs/RUNBOOK.md`).

Implementation notes (M4):
- Capabilities of a later phase than `app.platform.phase` (default `P1`) are rejected when an exam is configured, so an exam never promises AI or live proctoring before it exists. Superseded by the capability allow-list (AD-21) in live proctoring 1.
- The delivery jobs (snapshot job, exam clock) can be disabled with `app.jobs.enabled=false`; integration tests drive them explicitly.
- At publish, delivery creates one `NOT_STARTED` attempt per candidate (creation is not a state transition). Each snapshot-job pass also re-materializes cohort eligibility, so students added to a cohort later get an attempt and a snapshot (PRD EXM-6, F22).

Implementation notes (M5):
- **Event shape.** `AttemptLifecycleEvent` is a flat record with a `Kind` enum (like `ExamLifecycleEvent`), not a sealed hierarchy. Event contracts may depend on `java.*` only (§2.4 rule 4), so they cannot carry Jackson subtype annotations.
- **Server flags.** Server-observed flags (`DEVICE_CHANGE`, `LATE_SYNC_REJECTED`) are written by delivery to `proctoring.telemetry.flagged` as `FlagRaised` with `source=SERVER`, through the outbox (§4.1, §4.2). Proctoring persists and scores them in M8.
- **Heartbeat.** The heartbeat is handled in `delivery.web.AttemptHeartbeatController`, not in proctoring: it renews the delivery-owned session lock and acks with delivery data. Each heartbeat does a primary-key read of the attempt. Proctoring's `HeartbeatMonitor` (M8) reads `hb:attempts`. Acks go to the user queue, which reaches every tab of the user, so the ack echoes the sender's `clientInstanceId` and says `sessionValid`.
- **Start and resume.** `POST /start` also resumes a running attempt. If the browser session that holds the lock (or whose lock lapsed) comes back, it simply resumes. A different session can take over only after the lock lapses; the takeover rebinds `active_session_id` and raises `DEVICE_CHANGE`. Saves, state reads and section reads from any other session get `409 SESSION_REVOKED`. That is the "force-disconnected on its next request" of PRD AUTH-6.
- **Degraded lock (PRD F8).** Without Redis, the lock is a compare-and-set on `active_session_id`, with the new column `exam_attempts.session_seen_at` as the heartbeat.
- **Save grace.**
  - Saves are accepted while IN_PROGRESS, and for an attempt auto-submitted at its deadline, until `deadline + 5 s`. A running section accepts saves until `sectionDeadline + 5 s` (F17, F18).
  - The section-expiry timer therefore acts only after the grace has passed. When the final section's timer ends before the attempt deadline, the attempt is auto-submitted (reason `FINAL_SECTION_TIME_UP`).
  - M7: grading must not read the answers of an AUTO_SUBMITTED attempt before `deadline + 5 s`.
- **Stored answers.** Answers store the per-attempt opaque option IDs exactly as delivered. Grading maps them back through the snapshot.
- **Consent.** The DPDP notice is a versioned template (`ConsentNotice`), rendered from the exam's title, capabilities, retention and `app.attempts.grievance-contact`. Publish pins the version in `exams.consent_version`. A consent stores the SHA-256 of the exact rendered text.
- **Baseline photo.**
  - The upload policy is issued only after an ACCEPTED consent.
  - The key is `evidence/{examId}/{attemptId}/baseline-{uuid}.jpg`, so the retention purge covers baselines too.
  - The face-count and pose check of step 8 runs client-side and arrives with MediaPipe in P2. In P1 the photo is captured, uploaded and HEAD-verified.
- **System check.** The server re-validates the measured values: RTT, downlink, display, camera resolution and display surface. It identifies the browser from the server-observed User-Agent, with the minimum version in `app.attempts.min-browser-major`.
- **Frontend.** The System Check measures downlink with a timed fetch of `/speedtest.bin`, 256 KB of random (incompressible) bytes served with the SPA. RTT is the median of five `GET /api/auth/csrf` round trips. The exam runtime keeps answers in IndexedDB (`exam-runtime` / `answers`, latest change per item) and re-flushes on reload and on reconnect.
- **Timers.** Auto-submit, section expiry and auto-resume run on every node (`FOR UPDATE SKIP LOCKED` + `@Version`) and are switched off together with the other jobs by `app.jobs.enabled=false`.

Implementation notes (M6):
- **Telemetry storage.** `POST /api/attempts/{id}/telemetry` (proctoring) stores client flags in `proctoring.risk_flags` at ingestion. The `(attempt_id, batch_id, client_seq)` unique key makes a retried batch a no-op. Each new flag is published as `FlagRaised` with its `flagId` (an additive field) on `proctoring.telemetry.flagged`. Server flags carry `flagId = null` and are stored by the M8 indexer when consumed.
- **Accepted codes.** Only codes a browser can observe, of the delivered phase, are accepted (`FlagCode.clientReportable`, `phase`). HEARTBEAT_LOST, DEVICE_CHANGE, LATE_SYNC_REJECTED and the other server-observed codes get 400. Ownership and state come from the new `AttemptQueryFacade.context` (§2.5). Telemetry for an ended attempt is accepted and dropped.
- **Client queue.** The client merges repeats of a code within 10 s, sends closed flags every 5 s and HIGH/CRITICAL codes at once, and retries a failed batch with the same batchId (PRD LCK-8).
- **Overlays.** Overlays replace the question area while the top bar with the timer stays visible (LCK-9). After a reload, missing screen or camera streams show the same overlays to re-acquire them (SYS-2).
- **Watermark.** The text is an SVG data-URI tile, so it is not editable DOM text. A MutationObserver plus a 5 s computed-style check report WATERMARK_TAMPERED at most once per 30 s and re-render the layer.
- **Spotlight.** A CSS radial mask; hit-testing is unaffected, so the whole option row stays clickable (SPT-3).
- **UI layout.** The candidate UI follows the familiar coding-assessment layout (dark top bar with section tabs, timer and Submit; numbered question rail; statement/answer split; footer navigation) under this platform's own neutral branding.

Implementation notes (M7):
- **Grading API.** `GradingFacade.grade(examId, requests)` grades a whole attempt in one call. Requests carry stable option IDs: delivery maps the stored opaque IDs back through the snapshot. The response carries scores and key-free explanations only.
- **Overrides.** `createOverride` checks that the paper item belongs to the exam's paper and serves that question version (FIXED, or a frozen pool member). A corrected key must keep the type and, for MCQ, the option IDs, and must pass the authoring validators.
- **When grading runs.** It is triggered by `delivery-grading` (lifecycle event) and by a 5 s sweep on every node. An attempt auto-submitted at its deadline is graded only after `deadline + 5 s` (the save grace). Each attempt is claimed with `FOR UPDATE SKIP LOCKED`. Grading goes SUBMITTED/AUTO_SUBMITTED/TERMINATED → GRADING → GRADED in one transaction, with item scores, a `score_history` row (INITIAL_GRADING) and the GRADING_STARTED and GRADED events.
- **Regrade.** A regrade creates the override and then re-scores every GRADED attempt whose snapshot contains that paper item and question version (GRADED → GRADING → GRADED, history with reason and actor). Attempts not yet graded pick the override up automatically. A GRADED event with a reason is pushed to the candidate as RESULT_UPDATED (GRD-6). An accepted late answer re-scores the same way (reason LATE_ANSWER_ACCEPTED).
- **Release.** MANUAL releases via `POST /release`. The exam clock releases AT_HARD_CLOSE exams once CLOSED, and AFTER_REVIEW exams once no attempt has `review_hold` (holds are maintained from the review lifecycle in M8). It archives exams 365 days after release.
- **Candidate results.** `GET /api/me/results/{attemptId}` returns RELEASED, UNDER_REVIEW (withheld, or not yet graded) or INVALIDATED (no score). FULL_REVIEW shows the questions as delivered, the candidate's answers, marks and explanations, and, once released, the correct answers mapped to the candidate's opaque option IDs via `GradingFacade.releasedKeys` (RES-2, CLAUDE.md invariant 2 exception).
- **Dashboard.** It reports counts by state, absentees (derived), withheld/invalidated counts, score statistics with a 10-bucket histogram, and per (paper item, question version) difficulty p and discrimination D (upper − lower 27 % by total). The flag summary and review progress join with the M8 review queue.
- **CSV.** RFC 4180 quoting with a formula-injection guard. Invalidated attempts are excluded unless `includeInvalidated=true`. Withheld and absent attempts are marked. Each export is audited.

Implementation notes (M8):
- **Flag storage.** Client flags are stored by the telemetry endpoint. Server flags (from delivery, identity, and proctoring's own HeartbeatMonitor) are stored by `proctoring-review-indexer` when they arrive without a `flagId`. Every flag triggers a `RiskScorer` recomputation into `attempt_risk`: sum of weights × occurrences, 3× cap per code, dismissed flags excluded, any CRITICAL → HIGH.
- **Case creation.** A review case opens at MEDIUM or above or on a CRITICAL flag (REV-1), when an attempt is terminated (`proctoring-live`), or by an examiner (`POST /api/review/attempts/{id}/case`). Open cases track band and flag count, and their submission time orders the queue (REV-2).
- **Holds.** Case events (`proctoring.review.lifecycle`: OPENED, BAND_CHANGED, RESOLVED, REOPENED) drive `delivery-review-holds`. OPENED/REOPENED set `review_hold`; RESOLVED clears it; an INVALIDATED outcome sets `invalidated`, which a reopen clears. AFTER_REVIEW release waits for no holds (M7).
- **Review access.** ADMIN everywhere; EXAMINER for owned exams; PROCTOR for assigned candidates. A PROCTOR choosing INVALIDATED escalates the case (back to OPEN, `escalated`, ESCALATION note) for the exam owner (REV-5). Claims idle for 30 minutes are released by a leader job (REV-4). Every action is audited.
- **HEARTBEAT_LOST.** Raised once per silence: the IN_PROGRESS attempt's `hb:attempts` score is older than 45 s and no HEARTBEAT_LOST flag exists since that heartbeat. There is a 60 s startup grace, and ended attempts are removed from the ZSET.
- **Audit chain.** `hash = SHA-256(prevHash ‖ canonical(seq, eventId, occurredAt ms, actor, role, action, target, exam, attempt, ip, reason, canonical details))`. Canonical details sort keys and normalize numbers, so the jsonb round trip does not change the hash. The writer appends under the locked `chain_head` and dedupes by eventId. `POST /api/admin/audit/verify` walks the chain and reports the first missing, unlinked or altered row, or a head mismatch. `audit_logs` is append-only by trigger and grants. The audit search is ADMIN-only for now: the examiner view of their own exams would need an audit → delivery dependency.
- **Partition maintenance.** `delivery.answer_revisions` was missing its partition-maintenance bean since M5; it is registered now.
- **Correct answers.** Released FULL_REVIEW results now include `correctAnswer` per item: opaque option IDs, the true/false value, or accepted answers per blank, honouring regrade overrides (RES-2).

Implementation notes (M1, see the repository `docker-compose.yml`):
- `minio` and `minio-init` use the source-built `examplatform/minio` image (AD-19); `mc` ships in the same image.
- Kafka has an extra `HOST://localhost:9094` listener for a locally run app. Because `backend` is an internal network (no published ports), `docker-compose.override.yml` (auto-loaded in dev only) publishes the data-store ports on `127.0.0.1` through a separate `devhost` network. Production passes explicit `-f` files and never loads it.
- Judge0, LiveKit and the observability stack are added to compose in the milestones that use them (P3, P4, M9), each with its config files.
- The JVM runs in UTC (`TimeZone` pinned in `main`, `-Duser.timezone=UTC` in the image, tests and `bootRun`), so the JDBC session zone is always UTC.

Implementation notes (live proctoring 1):
- **Rooms and identities.** One SFU room per exam (`exam-{examId}`). Candidates join as `c:{attemptId}`, so nothing personal reaches LiveKit; staff join hidden as `s:{userId}`. Candidate grants publish camera and screen only and cannot subscribe or send data; staff grants subscribe only. Tokens live 10 minutes (`app.livekit.token-ttl`): clients fetch a new one for every (re)connect and LiveKit refreshes it while connected, so access ends shortly after the attempt.
- **Media.** The browser publishes clones of the System Check streams with simulcast: camera high ≤480p/15 fps, low 160p/5 fps; screen high ≤1080p/5 fps, low ≤720p/1 fps. No audio. The grid subscribes to low layers of the proctor's own candidates only; the focus view switches that candidate to high. Nothing is recorded (LIV-7).
- **Presence.** LiveKit webhooks update `live:exam:{examId}`; stale (older) events are ignored per participant. Tile deltas (`{type: tile|staff, ...}`, null = unchanged, IDs only, no names) go to `/topic/exams/{examId}/live` through `WsFanout` after commit, from the webhook, `proctoring-live` (attempt state) and `proctoring-review-indexer` (band and last flag).
- **LIV-2 cap.** On a LIVE_PROCTORING exam each assignment change is checked: nobody may cover more than 50 candidates (a whole-exam row covers everyone). Candidates materialize at publish, so publish does not check it; the Proctors tab shows coverage and can split candidates round-robin. The UI warns above 30.
- **LIV-6.** Candidate and proctor clients rely on LiveKit's resume for short outages and otherwise reconnect with backoff (1, 2, 4, 8, 15, 30 s) and a fresh token. Streaming never blocks, pauses or ends the exam; HEARTBEAT_LOST and the media-ended flags already cover genuine losses.
- **Deployment (LP1).** `--profile live` runs `livekit/livekit-server:v1.13.10` with its config passed in `LIVEKIT_CONFIG` (keys from `.env`), Caddy proxies `live.exam.localhost`, and media uses TCP 7881 / UDP 50000-50100. For a locally run app, `docker-compose.override.yml` publishes signaling on `127.0.0.1:7880` and the webhook targets `host.docker.internal:8080`.

Implementation notes (live proctoring 2):
- **Commands.** Pause, resume, extend and terminate stay in delivery (`ProctorCommandService`); warn, message, notes, raised hands and evidence live in proctoring (`ProctorActionService`), all REST with `Idempotency-Key` (AD-8) and audited. Message text is stored in `proctoring.proctor_messages` (V11) and pushed to the candidate, but never written to audit details or logs.
- **Warnings.** A warning inserts a server-sourced PROCTOR_WARNING flag (weight 0) and a `FlagRaised` through the outbox, so the review indexer, live tiles and alerts treat it like any flag. The candidate sees a modal without a close button until it is acknowledged; unacknowledged warnings are fetched again after a reload.
- **Raised hands.** One open hand per attempt (unique partial index). A proctor's Message to that attempt closes the hand; Dismiss closes it without a reply. Assigned proctors see their candidates' hands on the grid and in the focus view.
- **Alerts.** `proctoring-alerts` consumes `proctoring.telemetry.flagged` and pushes FLAG alerts for severity MEDIUM and above; `proctoring-live` pushes AUTO_RESUMED when delivery resumes a pause with reason `AUTO_RESUME` (LIV-4). Alerts never act on the attempt (invariant 6).
- **Evidence.** `proctoring.evidence_objects` (V11) holds MANUAL_CAPTURE rows (AD-22). Reviewers list them per attempt and open each through a 5-minute presigned GET (`/api/evidence/{id}/url`, audited as EVIDENCE_VIEWED). `purge_after` is set by the retention purge in the privacy milestone.

Implementation notes (privacy essentials):
- **Retention (PRV-2, F27).** `proctoring-retention` turns RESULTS_RELEASED into `proctoring.exam_retention` (V13: release + `evidenceRetentionDays`, default 90) and sets `purge_after` on the exam's evidence rows. `RetentionPurgeJob` (`ProctoringJobs.retentionPurge`, 03:00 Asia/Kolkata, ShedLock) deletes each due attempt's `evidence/{examId}/{attemptId}/` prefix (captures and the baseline photo), marks its evidence rows purged and records `attempt_purges`; attempts with an OPEN/IN_REVIEW case wait, and the exam completes once none is left. Each run is audited as EVIDENCE_PURGED with counts only. MinIO keeps the 200-day backstop (AD-13).
- **Export (PRV-3).** JSON at `reports/privacy-exports/{userId}/{requestId}.json`: profile, attempts with the candidate's result view (scores only when RELEASED), flags, evidence list (kind, time, purged; no keys or URLs) and proctor messages. No answers, keys or credentials. A bucket rule expires exports after 30 days; downloads are 5-minute links, audited.
- **Erasure (PRV-3, USR-5).** `User.anonymize` replaces email (`erased-{id}@anonymized.invalid`), name and external ID, clears the password, sets ANONYMIZED and revokes sessions (refresh tokens and the `user:tva` cache). Attempts, scores and audit rows stay, keyed by the now anonymous user ID. Requests and outcomes are audited (PRIVACY_REQUESTED, PRIVACY_DEFERRED, PRIVACY_COMPLETED, USER_ANONYMIZED).

Implementation notes (M9 hardening):
- **Session freshness on the socket (ATT-4, AUTH-2).** A STOMP session keeps the access token from its handshake, and `StompAuthInterceptor` rejects frames after that token expires (15 min), so revocation also reaches open sockets. The browser therefore renews its session while an attempt runs, at once and then every 10 minutes (`keepSessionFresh`), and reconnects STOMP after every successful refresh (`onSessionRefreshed` → `reconnect`). Before this, heartbeats went silent about 60 s after expiry (the client only noticed after 30 s without an ack), long enough for the 45 s HEARTBEAT_LOST rule to flag every candidate about every 15 minutes. Found by the load test.
- **On-demand snapshots (F22).** A candidate who passes the System Check without a snapshot now gets only their own (`SnapshotService.generateForAttempt`). Previously the check ran the whole exam's generation pass inside the request, including eligibility sync and the exam status update. With checks open from T0 − 60 min, early checkers duplicated the job and contended on the exam row's optimistic lock (seen once in the load test).
- **Login limit.** `login:ip` is a burst of 100, then 60 per minute: a 300-candidate cohort behind one campus NAT signs in within about 4 minutes. The per-email lockout (5 per 15 min) still stops guessing (§6.4).
- **Audit verification.** `ChainVerifier` verifies up to the head read at the start, in one REPEATABLE READ snapshot, so rows the writer appends meanwhile are not reported as a break.
- **Load and chaos tests.** `load-tests/` (k6 1.8.3 from Docker) seeds an exam through the public APIs and drives it through Caddy and both replicas with the browser protocol (cookies, CSRF, STOMP heartbeats). `autosave-steady.js` is P1 acceptance 14, and measures proctor push latency across replicas (acceptance 18). `deploy/scripts/chaos.sh` kills a replica, restarts Redis and stops Kafka during a run (F7, F8, acceptance 17). Results are in `docs/P1-ACCEPTANCE.md`.

Implementation notes (production readiness):
- **Meters (§7.4, NFR-11).** Added `exam.answer.save.latency{outcome}` (histogram), `exam.attempts.active{state}` and `snapshot.job.progress{kind}` (`DeliveryMetrics`, read on scrape and cached for 10 s, the same value on every node, so dashboards use `max`), `proctoring.flags{code,source}` (counted once by the review indexer after commit) and `ws.sessions`. HTTP and outbox latency publish histogram buckets. Kafka consumer lag comes from the Kafka client metrics (`kafka_consumer_fetch_manager_records_lag_max`, the group derived from `client_id`). `judge0.*` waits for P3.
- **Log correlation.** MDC carries `requestId`, `traceId`/`spanId` (Micrometer Tracing), `userId` (after authentication), `attemptId`/`examId` (from the request path, UUIDs only) and, in Kafka listeners, `eventId` and `messageKey`. The docker profile logs ECS JSON; Alloy turns those IDs into Loki structured metadata, not labels.
- **Tracing (AD-25).** Sampling defaults to 10 % (`TRACING_SAMPLING_PROBABILITY`). Unsampled requests still propagate `traceparent` (flags `00`), so the consumers make the same decision. Spans are exported to Tempo only with `TRACING_EXPORT_ENABLED=true`; production sets it.
- **Alerts.** `deploy/observability/alerts.yml` covers replicas, save p95 (NFR-2), 5xx rate, HEARTBEAT_LOST bursts, snapshot failures, outbox backlog, consumer lag, PostgreSQL/Redis health and capacity, WAL archiving, disk and backup age. Alertmanager e-mails through the SMTP relay; the password is a compose secret. Each alert names its section in `docs/RUNBOOK.md`.
- **Backups (AD-24).** PostgreSQL archives WAL itself (`archive_timeout=60`) and `backup.sh` takes a nightly `pg_basebackup`, keeps 7 days (never fewer than 2), prunes WAL older than the oldest base, mirrors MinIO and reports `exam_backup_last_success_timestamp_seconds{kind}` through node-exporter's textfile collector. `pg-restore.sh drill` restores into a networkless throwaway container and checks counts, the newest answer and the audit chain's links and head. `restore` does the same into the live volume after copying it aside.
- **Proxy upstreams (F7, NFR-5).** Caddy resolves the replicas as separate upstreams (`dynamic a app 8080`, refreshed every 2 s), health-checks each on its own every 2 s, and retries a refused connection on another replica for up to 10 s. Before this, `reverse_proxy app:8080` was a single upstream: a health check that hit a starting or stopping replica through Docker DNS marked the whole upstream down. A rolling upgrade returned 503 to 18 of 210 probe requests that way; with per-replica upstreams the same run had 0 of 230.
- **Upgrades.** `rolling-upgrade.sh` starts two new replicas beside the old ones, waits for health, then stops the old ones (NFR-5). Migrations must stay compatible with the previous release.
- **Security review.** Findings, fixes and accepted risks are in `docs/SECURITY-REVIEW.md`.

Production deltas (superseded by AD-24 for the single-VM deployment; still the target for a multi-host setup):
- Judge0 runs on a dedicated VM (privileged workers never share a host with data stores).
- Kafka runs 3 brokers. Managed PostgreSQL with PITR. MinIO runs as a 4-node erasure set with SSE-S3.
- LiveKit runs on a host with public IP/UDP and TURN/TLS enabled for restrictive campus networks.

---

## 7. Cross-Cutting Concerns

### 7.1 Background jobs

| Job | Module | Trigger | Concurrency control |
|---|---|---|---|
| OutboxRelay | shared | NOTIFY + 500 ms poll | ShedLock leader |
| SnapshotJob | delivery | every 1 min: exams with `entry_opens_at − lead ≤ now` and status SCHEDULED | ShedLock; per-attempt insert idempotent |
| ExamClock (open/close/hard-close) | delivery | every 15 s | ShedLock; `@Version` on Exam |
| AutoSubmitScheduler | delivery | every 2 s: `status='IN_PROGRESS' AND deadline_at <= now()` `FOR UPDATE SKIP LOCKED LIMIT 100` | All nodes (SKIP LOCKED) + `@Version` |
| AutoResumeScheduler | delivery | every 5 s: paused beyond `max_pause_minutes` | Same pattern |
| SectionExpiryScheduler | delivery | every 2 s: `section_deadline_at <= now()` | Same pattern |
| HeartbeatMonitor | proctoring | every 5 s | ShedLock |
| ReviewClaimTimeout | proctoring | every 1 min | ShedLock |
| RetentionPurgeJob | proctoring | daily 03:00 IST | ShedLock; per due exam deletes each attempt's `evidence/{examId}/{attemptId}/` prefix unless its review case is open (F27) |
| Privacy deferred retry | identity | hourly | ShedLock; re-publishes DEFERRED requests (AD-23) |
| PrivacyRequestJob | identity | every 5 min | ShedLock |
| SimilarityScheduler | execution | on `exam.lifecycle` CLOSED | Per (exam, question, language) unique row |
| PartitionMaintenanceJob | shared | daily 02:10 IST | ShedLock |
| ProcessedEventsCleanup | shared | daily: delete `processed_at < now() − 14 d` (> max topic retention used by idempotent consumers) | ShedLock |

### 7.2 Capacity estimate (300 concurrent, steady state)

| Flow | Rate | Path |
|---|---|---|
| Answer saves | ~30/s (1 per candidate per 10 s), peaks ~100/s | PG single-statement upsert + revision insert |
| Heartbeats | 20/s | Redis only |
| Telemetry batches | ≤ 60/s | PG insert + outbox |
| Outbox → Kafka | 100–250 events/s peak | Single relay, batched |
| Code Runs (P3) | burst up to 30/s at deadline; executed ≤ 2 concurrent batches | Redis + Kafka + Judge0 |
| T0 start burst | 300 in ~60 s | Redis snapshot hit; 1 PG UPDATE each |
| HikariCP | 20 per instance (2 instances = 40) | PG `max_connections=200` |

### 7.3 Infrastructure failure matrix

| Component down | Immediate effect | Behavior | Recovery |
|---|---|---|---|
| One app node | Its WS sessions drop | Clients reconnect via proxy to another node; locks keep sessionId (cookie `sid` unchanged), so no takeover flag | Automatic |
| PostgreSQL | Saves fail | Client buffers in IndexedDB; starts fail with 503; schedulers pause | On recovery, flush; AutoSubmitScheduler catches overdue attempts (grace honored by receipt time ≤ deadline+5 s only) |
| Redis | Cache/lock/rate-limit loss | Snapshot reads fall back to PG; lock falls back to `exam_attempts.active_session_id` compare-and-set; rate limits per policy fail mode; WS fan-out falls back to local-only delivery (alerts may be missed; clients poll `/state` every 30 s when no heartbeat-ack) | Caches warm lazily; monitor grace 60 s |
| Kafka | Async flows stall | Outbox accumulates (durable); exam taking unaffected; Runs return 503 | Relay drains in order |
| MinIO | Evidence uploads fail | Flags recorded with `evidence_missing` | None needed |
| Judge0 | No execution | Runs 503; Submits and final evaluations retry via retry topics (~13 min total) → DLQ → EVALUATION_FAILED (PRD:COD-8) | ADMIN DLQ re-drive (`POST /api/admin/code/dlq/redrive?examId=`) |
| LiveKit | No live video | Exam continues; tiles show disconnected | Clients auto-rejoin |

### 7.4 Observability
- Micrometer with a Prometheus registry. Key meters:
  - `exam.attempts.active{state}`, `exam.answer.save.latency`, `exam.answer.save.rejected{reason}`
  - `outbox.backlog`, `outbox.publish.latency`
  - `kafka.consumer.lag{group}`, `judge0.leases.inuse{pool}`, `judge0.exec.latency`
  - `proctoring.flags{code}`, `ws.sessions`, `snapshot.job.progress`
- OpenTelemetry tracing. `traceparent` is propagated through outbox headers into Kafka and out to consumers, so one trace links HTTP Submit → worker → Judge0 → grading.
- Logs are JSON, with MDC `traceId`, `attemptId`, `examId` and `userId`. Answers, source code and images are never logged.

### 7.5 Testing strategy
- **Domain unit tests** (no Spring): `AttemptTransitions` exhaustive matrix (every state × command), `DeadlinePolicy` property-based tests, `GradingEngine` fixtures (≥ 20 cases, PRD:P1-AC10), `RiskScorer`, `PaperResolver` determinism.
- **`@ApplicationModuleTest` per module**, with facades mocked.
- **Integration**: Testcontainers (PostgreSQL 16, Redis 7, Kafka 4 KRaft, MinIO). Covers outbox crash recovery, consumer idempotency, partition creation, and the audit chain tamper test.
- **Contract tests**: student-facing JSON never contains `correct`, stable option IDs, or hidden tests (PRD:QB-6).
- **Load**: k6 scenario for the T0 burst plus 30-minute steady autosave at 300 virtual users (PRD:NFR-2).
- **Chaos** (manual script): kill an app node, Redis and Kafka during a load run, and assert zero acknowledged-answer loss.

---

## 8. Traceability (pattern → problem → PRD)

| Pattern / mechanism | Where | Solves | PRD |
|---|---|---|---|
| Strategy + sealed records + record-pattern dispatch | assessment.grading | Per-type grading without instanceof chains; compile-time exhaustiveness on payloads | GRD-1/2, PAP-3 |
| Validator registry (per-type) | assessment.validation | Type-specific authoring rules incl. ReDoS guard | QB-3 |
| Polymorphic JSON (Jackson subtypes) + JSONB | assessment.question | Extensible types without schema migrations | QB-2, QB-5 |
| Immutable versions + DB trigger | assessment | Regrade/dispute integrity | QB-4, SNP-2 |
| Aggregate (Paper → Section → Item) + frozen pools | assessment.paper | Paper consistency after publish | PAP-1/2, EXM-4 |
| State pattern as transition table + optimistic locking | delivery.attempt | Legal transitions, race safety | 7.1, ATT-*, LIV-3 |
| Value object `CapabilitySet` (EnumSet) + presets | delivery.exam | Composable proctoring without strategy explosion | EXM-2 |
| Transactional Outbox + idempotent consumers | shared.outbox | No dual writes; at-least-once integration | AUD-3 |
| Observer via Kafka consumer groups | all | Decoupled reactions (grading, alerts, review, audit) | FLG, REV, GRD |
| Hash-chained append-only log | audit | Tamper evidence | AUD-1/2 |
| Lease semaphore + topic split | execution | Sandbox protection under Run spam | COD-3/4/8 |
| Distributed lock (Lua CAS) | shared.coordination | Single active session | AUTH-6 |
| Pure policy objects (`DeadlinePolicy`, `RiskScorer`) | delivery, proctoring | Testable time and risk rules | ATT-2/3, FLG-3 |
