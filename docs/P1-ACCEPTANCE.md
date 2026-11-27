# P1 acceptance matrix

Status of the 18 P1 acceptance criteria (PRD §10) at the end of M9. Each criterion maps to the automated tests that prove it, and every test's `@DisplayName` or `it(...)` title cites the criterion or the requirement behind it.

How the checks run:
- **Backend tests:** `./gradlew check` runs unit, module and architecture tests plus the Testcontainers suite.
- **Frontend tests:** `corepack pnpm test` runs vitest.
- **Load and chaos:** see `load-tests/README.md`.

| # | Criterion (short) | Proven by | Status |
|---|---|---|---|
| 1 | One snapshot per candidate, no duplicate questions, pinned versions, seed; re-run adds none | `SnapshotGenerationIT` (P1-AC1), `PaperResolverTest` (SNP-1 + P1-AC1) | ✅ |
| 2 | Different orders per candidate, identical across reloads | `SnapshotGenerationIT` (P1-AC2), `PaperResolverTest` (P1-AC2, same seed reproduces) | ✅ |
| 3 | Offline 2 min, 5 answers acknowledged on reconnect, highest clientSeq wins | `AutosaveIT` (P1-AC3), `answerSync.test.ts`, `answerBuffer.test.ts` | ✅ |
| 4 | Deadline passes while disconnected: AUTO_SUBMITTED within 5 s, later saves go to late answers with LATE_SYNC_REJECTED | `AutosaveIT` (P1-AC4) | ✅ |
| 5 | Second browser blocked; takeover after 60 s silence with DEVICE_CHANGE | `AttemptRuntimeIT` (P1-AC5) | ✅ |
| 6 | Extended display fails step 4; Start impossible | `SystemCheckIT` (P1-AC6), `checks.test.ts` | ✅ |
| 7 | Non-"monitor" surface fails step 6 | `SystemCheckIT` (P1-AC7) | ✅ |
| 8 | Fullscreen exit / tab switch > 2 s: blocking overlay, timer continues, flag with duration | `useLockdown.test.ts` (LCK-1/2/8), `TelemetryIT` (P1-AC8) | ✅ |
| 9 | +25 % scales deadline and sections; accessibilityMode disables the spotlight | `AttemptRuntimeIT` (P1-AC9), `DeadlinePolicyTest`, `AccommodationTest`, `Watermark.test.tsx` (SPT-1/2) | ✅ |
| 10 | Grading fixture ≥ 20 hand-computed cases (MCQ_MULTI PARTIAL, FIB regex, negative marks, unanswered = 0) | `GradingEngineTest` (P1-AC10) | ✅ |
| 11 | Regrade re-scores affected attempts with old/new/reason/actor history | `GradingIT` (P1-AC11) | ✅ |
| 12 | Concurrent Pause and Submit: exactly one commits, the other gets 409 | `ProctorCommandIT` (P1-AC12) | ✅ |
| 13 | No correctness fields, stable option IDs or hidden tests in student responses | `AttemptRuntimeIT`, `PaperFlowIT`, `GradingIT` (P1-AC13), `ArchitectureRulesTest` | ✅ |
| 14 | 300 candidates start within 60 s and save every 10 s; NFR-2 holds for 30 minutes, zero lost acknowledged saves | `load-tests/autosave-steady.js`, results below | ✅ |
| 15 | Audit chain verifies untampered, fails after a modified row | `AuditChainIT` (P1-AC15), `ChainVerifierTest`, `HashChainTest` | ✅ |
| 16 | Watermark shows name, ID, IP and refreshing time; removing it raises WATERMARK_TAMPERED | `Watermark.test.tsx` (WMK-1/2/3), `TelemetryIT` | ✅ |
| 17 | App killed between state change and publish: event still delivered after restart, in order, no duplicate audit rows | `AuditChainIT` (P1-AC17: crash before marking published, single writer once each), `OutboxRelayIT` (per-key order), `ProcessedEventGuardIT`, `deploy/scripts/chaos.sh` (live kill) | ✅ |
| 18 | Proctor command on instance A reaches a candidate on instance B within 2 s; `ApplicationModules.verify()` passes | `WsFanoutIT` (AC-18), `ModularityTests`, `autosave-steady.js` `proctor_push_ms` across 2 replicas | ✅ |

## Load test results (criterion 14, 18; NFR-1, NFR-2, NFR-3)

Reference setup:
- **Stack:** one Windows 11 workstation (24 logical cores) running the full Docker Compose stack: 2 app replicas, Caddy, PostgreSQL 16, Redis 7, single-broker Kafka and MinIO.
- **Load generator:** k6 1.8.3 in a container on the same host.
- **Data:** seeded through the public APIs: 300 candidates, a 3-section paper with POOL items, and a LOCKDOWN exam.
- **Candidate behaviour:** sign-ins spread over the 5 minutes before T0, Start within 60 s of T0, a save every 10 s, and a STOMP heartbeat every 15 s.
- **Proctor:** an admin extends a random attempt every 20 s.

| Run (2026-11-27) | Save p95 (≤ 300 ms) | Start p95 (≤ 2 s) | Section p95 (≤ 800 ms) | Proctor push p95 (≤ 2 s) | Lost acked saves | Failed saves |
|---|---|---|---|---|---|---|
| Steady, 30 min, 300 candidates | 19.3 ms | 24.6 ms | 9.1 ms | 29 ms (4 samples, see note) | **0** | 0 |
| Steady, 10 min, 300 candidates | 18.8 ms | 27.5 ms | 10.0 ms | 31 ms (21 samples) | **0** | 0 |
| Chaos, 30 min, 300 candidates | 20.4 ms | 24.1 ms | 9.2 ms | p90 34 ms, p95 5.5 s (81 samples) | **0** | 1 of 57,892 requests |

In the 30-minute steady run, 36,450 heartbeats were acknowledged. All 1,200 checks passed: sign-in, System Check, Start and section fetch for each of the 300 candidates.

Chaos drill (`deploy/scripts/chaos.sh`, during the chaos run):
- **App replica killed (F7):** restarted after 60 s and ready again 10 s later. Clients reconnected without intervention (135 WebSocket reconnects), and no acknowledged answer was lost.
- **Redis restarted (F8):** saves, sessions and the fan-out recovered with no failed save.
- **Kafka stopped for 60 s:** 2 events waited in the outbox and drained 12 s after the broker returned. 0 duplicated audit rows (acceptance 17).
- **Proctor pushes during the outage:** pushes issued while Kafka was down waited for it (max 62 s), which is why the chaos p95 is 5.5 s. The candidate's new deadline still reached the client within 15 s through the heartbeat acknowledgement. NFR-2's 2 s target is steady-state; the chaos threshold checks p90 instead, and the steady runs meet the p95 target.

Note on the first 30-minute run: the proctor scenario's own session expired after 15 minutes (the harness did not refresh it), so only 4 pushes were measured. The harness now renews its session like the browser does. The 10-minute rerun measured 21 pushes, and the chaos run 81.

Defects the load test found and M9 fixed:
1. **False HEARTBEAT_LOST every 15 minutes.** The heartbeat socket kept an expired access token. The fix is a proactive session refresh plus a STOMP reconnect (frontend, `sessionKeeper.test.ts`).
2. **Whole-exam snapshot generation from the System Check.** An early check ran the generation for every candidate. It now generates per attempt (`SystemCheckIT` F22 test).
3. **Login limit too low for a NAT'd cohort.** Raised with approval (ARCHITECTURE §6.4).
4. **False tamper report.** Audit-chain verification could report tampering while rows were being appended (`ChainVerifierTest`).
