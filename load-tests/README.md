# Load and chaos tests

These cover PRD NFR-1 (300 concurrent attempts), NFR-2 (p95 latencies), NFR-3 (no acknowledged answer lost) and P1 acceptance criteria 14, 17 and 18. They drive the real stack through Caddy, TLS and both app replicas, using the browser's own protocol: cookie auth, CSRF, and STOMP heartbeats over `/ws`.

k6 runs from the pinned `grafana/k6:1.8.3` image, so nothing needs installing. Everything runs from the repository root.

## 1. Start the stack (two app replicas, no dev port publishing)

```bash
bash deploy/scripts/gen-dev-env.sh            # once; creates .env with the bootstrap admin
cd frontend && corepack pnpm build && cd ..   # the proxy serves frontend/dist
docker compose -f docker-compose.yml -f deploy/compose.loadtest.yml up -d --build app proxy
```

## 2. Seed an exam (about 5 minutes)

```bash
docker compose -f docker-compose.yml -f deploy/compose.loadtest.yml run --rm k6 run /scripts/seed.js
```

The seed uses only the public APIs and creates:
- an examiner and a cohort of `STUDENTS` (default 300) who accept their invites;
- a bank and a 3-section paper with POOL items;
- a LOCKDOWN exam whose entry opens `LEAD_MINUTES` (default 12) from now. Snapshots are generated 10 minutes before T0.

It writes `load-tests/out/fixture.json`, which is git-ignored because it holds the test password.

## 3. Run a scenario (start it right after seeding, before T0)

| Script | What it proves | Duration |
|---|---|---|
| `t0-burst.js` | F1: sign-in and System Check before T0, everyone presses Start within 60 s. Start p95 ≤ 2 s, section p95 ≤ 800 ms, saves kept | T0 + ~3 min |
| `autosave-steady.js` | Acceptance 14: the burst, then saves every 10 s with heartbeats for `STEADY_MINUTES` (default 30). Save p95 ≤ 300 ms, zero lost acknowledged saves. An admin extends random attempts every 20 s, so proctor push p95 ≤ 2 s is measured across replicas (acceptance 18) | T0 + 31 min |

```bash
docker compose -f docker-compose.yml -f deploy/compose.loadtest.yml run --rm k6 run /scripts/autosave-steady.js
```

k6 exits non-zero if any threshold fails. Each scenario needs a fresh seed, because an attempt can only be started once.

## Removing load-test data

`cleanup.sql` deletes everything the seed created (load exams, papers, banks, LT-* cohorts, load.* and ui.* accounts). Back up first and run it inside the container (piping a dump through Git Bash on Windows corrupts it):

```bash
docker compose exec -T postgres sh -c 'pg_dump -U exam_owner -Fc exam > /tmp/before.dump'
docker compose cp postgres:/tmp/before.dump backups/before-cleanup.dump
docker compose cp load-tests/cleanup.sql postgres:/tmp/cleanup.sql
MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U exam_owner -d exam -v ON_ERROR_STOP=1 -f /tmp/cleanup.sql
```

## 4. Chaos drill (F7, F8, outbox)

Seed again, then run the steady scenario with `CHAOS=1` and the drill in a second terminal:

```bash
CHAOS=1 docker compose -f docker-compose.yml -f deploy/compose.loadtest.yml run --rm k6 run /scripts/autosave-steady.js
bash deploy/scripts/chaos.sh
```

The drill does three things, each `CHAOS_STEP_SECONDS` (default 300) apart:
1. kills one app replica and restarts it 60 s later;
2. restarts Redis;
3. stops Kafka for 60 s.

It then waits for the outbox to drain and checks that no audit row is duplicated. Under chaos some saves fail and are retried by the client, so `save_errors` is allowed. `lost_acked_saves` must still be 0.

## Notes

- Logins are rate-limited per IP to a burst of 100, then 60 per minute (ARCHITECTURE §6.4). 300 candidates on one IP therefore sign in within about 4 minutes. The scripts honour `Retry-After`, as the browser does.
- Proctor push latency is measured from the event's server time to its arrival on the candidate's socket.
