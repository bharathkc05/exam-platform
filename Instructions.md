# Instructions.md

Guidance for Claude Code (and humans) working in this repository. Read this first in every session.

## 1. What this is

A HackerRank/HirePro-style online examination and proctoring platform. It is built as a **Spring Modulith modular monolith** and showcases rigorous OOAD in Java 21.

Source-of-truth documents (read the relevant sections before changing behavior):
- `docs/PRD.md` — what to build. Requirement IDs such as `ATT-2` and `SAV-5` are stable; cite them.
- `docs/ARCHITECTURE.md` — how to build it. Decisions `AD-1..AD-18`, DDL, topics, keyspace, contracts.

Precedence when they disagree: PRD (behavior) > ARCHITECTURE (structure) > this file (conventions) > existing code. Never silently resolve a conflict:
- Stop and flag it.
- If the user approves a change, update the document in the same change set.

## 2. Repository layout

```
backend/                  Spring Boot app (Gradle, Kotlin DSL), single deployable
  src/main/java/com/examplatform/{shared,identity,assessment,delivery,proctoring,execution,audit}
  src/main/resources/db/migration/   Flyway: V{n}__{module}_{desc}.sql
  src/test/java/...                  unit, module, architecture tests (no containers)
  src/integrationTest/java/...       Testcontainers suite (*IT)
  src/testFixtures/java/testsupport  shared test helpers (fixed clock, throwaway JWT keys)
frontend/                 React + TypeScript + Tailwind (Vite, pnpm)
  src/features/{auth,authoring,exams,exam-runtime,system-check,proctoring,review,live,results,admin}
  src/lib/{api,ws,idb,media,mediapipe-worker,watermark,time}
deploy/                   compose.prod.yml, caddy, postgres init, minio, observability/, scripts/ (env, backup, restore, upgrade, chaos)
docs/                     PRD.md, ARCHITECTURE.md, RUNBOOK.md, SECURITY-REVIEW.md, P1-ACCEPTANCE.md, diagrams/
load-tests/               k6 scenarios (t0-burst.js, autosave-steady.js)
docker-compose.yml        P1 core topology (ARCHITECTURE §6.5)
docker-compose.override.yml  dev-only port publishing (auto-loaded locally, never in production)
```

## 3. Commands

```bash
# One-time: generate .env (random secrets + ES256 JWT key; never committed).
# On Windows, if 6379 is reserved (Hyper-V range 6371-6470): REDIS_HOST_PORT=16379 bash deploy/scripts/gen-dev-env.sh
bash deploy/scripts/gen-dev-env.sh

# Infra (P1 core: postgres, redis, kafka, minio, proxy, app). docker-compose.override.yml publishes
# data-store ports on 127.0.0.1 for local runs; the MinIO image is built from source on first `up` (AD-19).
docker compose up -d postgres redis kafka minio minio-init
docker compose up -d --build app                # 2 app replicas in containers
docker compose --profile code up -d        # + Judge0 (P3)
docker compose --profile live up -d        # + LiveKit (P4)
docker compose --profile observability up -d   # Grafana at https://grafana.exam.localhost (admin / GRAFANA_ADMIN_PASSWORD)

# Production (one VM, AD-24): deploy, backups, restore drill, rolling upgrades and alerts are in docs/RUNBOOK.md
docker compose -f docker-compose.yml -f deploy/compose.prod.yml --profile observability up -d

# Backend (load .env first; it pins local connection settings over any machine-wide DB_URL etc.)
set -a; source .env; set +a
cd backend
./gradlew bootRun --args='--spring.profiles.active=local'
./gradlew test                              # unit + module tests (fast, no containers)
./gradlew integrationTest                   # Testcontainers suite
./gradlew check                             # everything incl. ArchUnit + ApplicationModules.verify()
./gradlew test --tests '*AttemptTransitionsTest'
./gradlew flywayInfo

# Frontend (pnpm comes from Node's corepack: `corepack pnpm ...` if pnpm is not on PATH)
cd frontend
pnpm install && pnpm dev
pnpm test            # vitest
pnpm lint && pnpm typecheck
pnpm build

# Load
k6 run load-tests/t0-burst.js
```

A task is not done until `./gradlew check` (and `pnpm lint typecheck test` for frontend changes) passes.

## 4. Non-negotiable invariants

These protect fairness, security and the PRD's guarantees. Never weaken one to make a test pass, a feature easier, or a demo work. If one blocks you, stop and ask.

**Server authority**
1. Time is server-authoritative. Deadlines come from `DeadlinePolicy` only. Client clocks never decide anything (`ATT-2..5`).
2. Answer keys, `correct` flags, stable option IDs and hidden tests never appear in any STUDENT-facing response, WS message, log or cache entry. Grading happens only inside `assessment` via `GradingFacade`, which returns scores only (`QB-6`, AD-5). The single exception is the released FULL_REVIEW result (`RES-2`): after results are released, assessment may return the correct option *texts* / accepted answers for that candidate's items through a dedicated facade call. Never before release, never stable option IDs, never hidden tests.
3. An answer is acknowledged only after the PostgreSQL commit (`SAV-1`). Saves are idempotent by `clientSeq`.

**State and data**

4. Attempt state changes go only through `ExamAttempt` methods and `AttemptTransitions`, with `@Version`. No direct `status` updates in SQL or repositories.
5. Published questions are immutable. Edits create a new version. Never bypass the DB trigger (since V15 it allows deleting a published version only when no paper refers to it, PRD QB-8).

**Proctoring**

6. AI and telemetry never change scores or attempt state automatically. Flags feed the review queue; humans decide (`FLG-4`).

**Events**

7. Every cross-module async effect is written to the outbox **in the same transaction** as the state change, via `OutboxWriter` (`@Transactional(MANDATORY)`). Never call `KafkaTemplate.send` from domain or application code. The only exception is `code.run.requested` (AD-3).
8. Every Kafka consumer is idempotent. It calls `ProcessedEventGuard.firstTime(group, eventId)` inside the same transaction as its effect.

**Modules**

9. Modules communicate only through `*.api` facades (IDs and DTOs) or event contracts in `shared.events`. Never import another module's `domain`, `persistence` or `web` packages, entities or repositories. Never join across schemas in SQL.

**Audit and privacy**

10. `audit.audit_logs` is append-only. Write only via the audit-writer consumer.
11. Never log answers, source code, images, tokens, passwords or consent text. Log IDs.
12. Presigned uploads are POST policies signed with the **public** S3 endpoint. Evidence never transits the app server (AD-13, `EVD-1`).

**Security**

13. Secrets come only from environment or config, never committed. Cookies are `HttpOnly; Secure; SameSite=Strict`. CSRF is on for every state-changing endpoint.

## 5. Backend conventions

### Language & style
- Java 21. Use `record` for DTOs, events, value objects and commands. Use `sealed` interfaces for closed hierarchies, and pattern-matching `switch` over them (no `instanceof` chains, no `default` on sealed switches unless a pair-match makes it unavoidable).
- No Lombok. Use constructor injection only, with no field `@Autowired`.
- Default visibility is package-private. Only `*.api` and `shared` types are `public` across modules.
- Inject `java.time.Clock` (`shared.time.ClockProvider`). Never call `Instant.now()` or `LocalDateTime.now()` directly.
- IDs are `UUID` generated by `UuidV7`. Marks and scores use `BigDecimal` (scale 2, `RoundingMode.HALF_UP`), never `double`.
- Return `Optional` from lookups. Never use `Optional` as a field or parameter.
- Immutable collections (`List.copyOf`, `Set.copyOf`) in record compact constructors.

### Layering inside a module
```
web          → controllers: auth, validation (Jakarta Validation), DTO mapping only
application  → services: @Transactional boundaries, orchestration, outbox writes
domain       → entities/aggregates/value objects/policies: no Spring annotations except JPA mapping
persistence  → Spring Data repositories, JdbcClient DAOs
messaging    → Kafka listeners (thin: guard → call application service)
api          → facades + DTOs exposed to other modules
```
- Put `@Transactional` on application services only, never on controllers or domain classes.
- Domain logic that is pure (deadlines, grading, risk scoring, transitions, pool resolution) has **zero** framework dependencies and is unit-tested directly.
- Aggregates collect domain events in a transient list. The application service drains them into `OutboxWriter` before commit.

### Persistence
- Flyway is the only schema source; `ddl-auto=validate`. One migration per change, and it touches only its own module's schema.
- Every entity uses `@Table(schema = "<module>")`. No cross-schema FKs.
- `spring.jpa.open-in-view=false`. All associations are LAZY. Use bidirectional mappings only inside an aggregate. Entity equality is by ID.
- JSONB uses `@JdbcTypeCode(SqlTypes.JSON)` with sealed interfaces and records. New payload types need: the record + `@JsonSubTypes` entry + validator + grading strategy + DB `CHECK` update + fixtures.
- Append-only, high-volume tables (`outbox_events`, `audit_logs`, `answer_revisions`, `code_telemetry_batches`) use `JdbcClient`, not JPA (AD-16).
- Optimistic lock failures map to 409 with `currentState`. Don't retry blindly in request paths.
- Scheduler queries over attempts use `FOR UPDATE SKIP LOCKED` plus aggregate methods.

### Messaging
- Topic names live in `shared.events.Topics`; never hard-code strings. Topics are declared as `NewTopic` beans and never auto-created.
- Events are `EventEnvelope` records. Changes within a version are additive only. A breaking change needs a new type name.
- Listener template:
  ```java
  @KafkaListener(topics = Topics.ATTEMPT_LIFECYCLE, groupId = "delivery-grading")
  void on(EventEnvelope<AttemptLifecycleEvent> e) { gradingOrchestrator.handle(e); } // service is @Transactional and calls ProcessedEventGuard first
  ```
- Message key = `attemptId` unless ARCHITECTURE §5.4 says otherwise.
- WebSocket pushes go only through `WsFanout.publish(...)`, never `SimpMessagingTemplate` directly (AD-9).

### Web/API
- Errors are RFC 9457 problem+json with a stable `code` (UPPER_SNAKE). Add new codes to `shared.web.ErrorCodes`.
- Proctor/admin commands and Submit honor `Idempotency-Key`.
- Every endpoint declares its roles with `@PreAuthorize` and checks resource ownership or assignment in the service.
- Rate-limited endpoints use the named policies in ARCHITECTURE §6.4.

### Naming
`*Facade` (cross-module API), `*Service` (application), `*Controller`, `*Repository`/`*Dao`, `*Listener` (Kafka), `*Job`/`*Scheduler`, `*Policy` (pure rules), `*Strategy`, `*Validator`. Test classes are `<Subject>Test` (unit), `<Subject>ModuleTest`, and `<Subject>IT` (integration).

## 6. Frontend conventions

- TypeScript `strict`. No `any` without a justifying comment.
- Server state uses TanStack Query; exam runtime state uses a small Zustand store. Feature folders own their components, hooks and API calls. Shared primitives live in `src/components/ui`.
- Exam runtime rules:
  - The timer displays `deadline − (Date.now() + serverOffset)`. The offset is re-synced from heartbeat acks, and the client never decides expiry by itself.
  - Every answer change goes to IndexedDB first (`src/lib/idb`), then a debounced (800 ms) `PUT` with an incrementing `clientSeq`. Flushes happen in order on reconnect.
  - Blocking overlays (fullscreen, screen share, camera, extended display) **hide** content and never pause the timer.
  - Telemetry is debounced and merged client-side (10 s window) before it is sent.
- MediaPipe runs in `src/lib/mediapipe-worker` (Web Worker, adaptive 5–10 fps). There is a main-thread fallback only if worker init fails.
- Chrome/Edge desktop only. Feature-detect at the System Check and never polyfill around missing APIs.
- Accessibility: the WCAG 2.1 AA target applies everywhere except the spotlight. `accessibilityMode` disables the spotlight and guarantees keyboard operation.
- Never store tokens in JS-accessible storage. Auth is cookie-only. Send `X-CSRF-Token` from the `XSRF-TOKEN` cookie.

## 7. Testing rules

- Every implemented requirement has at least one test whose `@DisplayName` cites the PRD ID, e.g. `"SAV-5: save after deadline+5s goes to late_answer_submissions"`.
- Required suites:
  - Unit, exhaustive: `AttemptTransitions` (every state × command), `DeadlinePolicy` (property-based), `GradingEngine` (fixture table ≥ 20 cases), `RiskScorer`, `PaperResolver` determinism, `RegexSafetyChecker`.
  - Module: `@ApplicationModuleTest` per module, with other modules' facades mocked.
  - Architecture: `ApplicationModules.verify()` + ArchUnit rules (ARCHITECTURE §2.4). These must never be disabled or `@Disabled`.
  - Integration (Testcontainers: Postgres 16, Redis 7, Kafka KRaft, MinIO): outbox crash/redelivery, consumer idempotency, optimistic-lock races (Pause vs Submit), autosave ordering, presign policy limits, audit-chain tamper detection.
  - Contract: student-facing JSON never contains `correct`, `expectedOutput`, stable option IDs or hidden-test data.
- Tests use a fixed `Clock`. No `Thread.sleep`; use Awaitility for async.
- When fixing a bug, add the failing test first.

## 8. How to work in this repo (agent workflow)

1. **Locate.** Find the PRD IDs and ARCHITECTURE sections the task touches, and read them. State them in your plan.
2. **Plan briefly.** List the files/modules you'll touch, the migration (if any), events (if any), and the tests. If the task crosses module boundaries, confirm the facade/event shape against ARCHITECTURE §2.5 first.
3. **Implement in thin vertical slices.** For each slice: migration → domain → application → web/messaging → tests. Keep slices compilable and green.
4. **Verify.** Run `./gradlew check` (and frontend checks if touched). Fix the root causes of failures; don't paper over them.
5. **Document drift.** If behavior or structure must deviate from the docs, stop and propose the doc change. After approval, update PRD/ARCHITECTURE in the same commit (add an `AD-n` row for structural decisions).
6. **Report.** Summarize what changed, the PRD IDs covered, tests added, and anything deferred.

Ask before:
- adding a dependency
- adding or renaming a Kafka topic, Redis key family or DB schema
- changing a public facade signature
- touching security config
- relaxing any limit in PRD §5 or ARCHITECTURE §6.4

Do not:
- add features outside the current phase
- introduce microservices, new brokers, or GraphQL
- add Lombok or MapStruct without approval
- use `@Async` for cross-module work (use the outbox)
- use Spring Modulith's event publication registry (AD-18)
- write to another module's tables
- generate placeholder or `TODO` code in committed work

## 9. Phase plan & milestones

Work strictly in phase order. Don't start a phase until the previous phase's PRD §10 acceptance criteria pass.

**P1 — Core Exam Engine**
1. M1 Skeleton: Gradle build, module packages + `package-info.java`, `shared` infra (outbox writer/relay, Kafka config + topics, Redis, S3 storage, WsFanout, rate limiter, problem+json, security filter), compose, `ModularityTests` green.
2. M2 Identity: auth (cookies, refresh rotation, CSRF), users, CSV import, cohorts, invites.
3. M3 Assessment: banks, versioned questions (MCQ/TF/FIB), validators incl. regex safety, papers, pool freeze, preview, import/export.
4. M4 Exams: exam config/capabilities/presets, publish/unpublish/cancel, eligibility, accommodations, exam clock, snapshot job + Redis cache.
5. M5 Attempt runtime: system check + consent + baseline, start with session lock, sections, server timer, heartbeat, autosave + IndexedDB, submit, auto-submit, late answers.
6. M6 Integrity UI: lockdown, overlays, telemetry, watermark + tamper check, spotlight, extended-display detection.
7. M7 Grading & results: strategies, orchestration, overrides/regrade, release modes, dashboard, CSV.
8. M8 Review & audit: P1 flags, risk scoring, review queue, audit writer + hash chain + verify.
9. M9 Hardening: load tests (NFR-2), chaos script, all P1 acceptance criteria.

**Agreed delivery path after P1 (2026-11):** M8 → Authoring UI → Exam management, admin and reviewer UI → Live proctoring 1 (LiveKit, candidate webcam + screen, proctor grid/focus) → Live proctoring 2 (proctor actions, raise hand, live alerts, proctor-triggered snapshot evidence) → Privacy essentials (retention purge, DPDP export/erasure) → M9 hardening → production readiness. All new screens follow the HackerRank-style layout and styling of the candidate UI. **Deferred to future work:** P2 client-side AI proctoring (MediaPipe, AI flags, tracker), P3 coding, session recording.

**P2 — AI Proctoring:** MediaPipe worker, AI flags + debounce, tracker heartbeat, evidence POST-policy pipeline, full review workflow, retention purge, DPDP export/erasure.

**P3 — Coding:** CODE type + hidden tests, Monaco, Run/Submit topics + workers + lease semaphore, final evaluation, telemetry + replay, JPlag, DLQ re-drive.

**P4 — Live:** LiveKit tokens/webhooks, proctor grid/focus, REST commands + STOMP push, raise hand, auto-resume.

## 10. Commits & PRs

- Conventional Commits with a scope and PRD IDs: `feat(delivery): idempotent autosave with late-answer capture [SAV-1, SAV-5]`.
- One logical change per commit. Migrations are never edited after merge; add a new one instead.
- PR description: what/why, PRD IDs, ARCHITECTURE sections touched, test evidence (`./gradlew check` output summary), and doc updates.

## 11. Quick reference

| Need | Where |
|---|---|
| Attempt transitions | `delivery.domain.attempt.AttemptTransitions`, PRD §7.1 |
| Deadline math | `delivery.domain.attempt.DeadlinePolicy`, PRD ATT-2/3 |
| Grading rules | `assessment.domain.grading.*`, PRD GRD-2, PAP-3 |
| Flag weights/bands | `proctoring.domain.FlagCode`, `RiskScorer`, PRD FLG-2/3 |
| Topics/keys/partitions | ARCHITECTURE §5.4 |
| Redis keys/TTLs | ARCHITECTURE §5.3 |
| DDL | ARCHITECTURE §5.2 |
| Endpoints/STOMP | ARCHITECTURE §6.2–6.3 |
| Rate limits | ARCHITECTURE §6.4 |
| Failure behavior | PRD §8, ARCHITECTURE §7.3 |
