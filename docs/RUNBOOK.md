# Operations runbook

How to deploy, run, back up, restore and upgrade the exam platform on one Linux VM (AD-24). Commands run from the
repository root on the VM. `dc` below is short for:

```bash
alias dc='docker compose -f docker-compose.yml -f deploy/compose.prod.yml --profile observability'
```

Add `--profile live` to the alias when live proctoring (LiveKit) is used.

## 1. What runs where

| Component | Role | State | Backed up |
|---|---|---|---|
| `proxy` (Caddy) | TLS, static SPA, routes `/api` and `/ws` to the app replicas | certificates (`caddy-data`) | No (re-issued) |
| `app` × 2 | Spring Boot application; one replica alone must carry the load (NFR-1) | none | No |
| `postgres` | All business data: users, exams, attempts, answers, scores, audit, outbox | `pg-data` | **Yes**: nightly base backup + continuous WAL archive |
| `minio` | Evidence (baseline photos, captures) and reports (CSV, privacy exports) | `minio-data` | **Yes**: nightly mirror |
| `redis` | Caches, session locks, rate limits, WebSocket fan-out | `redis-data` (AOF) | No: rebuilt from PostgreSQL (F8) |
| `kafka` | Event transport between modules | `kafka-data` | No: the outbox in PostgreSQL is the source of truth |
| `livekit` | Live video SFU (profile `live`) | none | No |
| Observability | Prometheus, Alertmanager, Grafana, Loki, Tempo, Alloy, exporters | own volumes | No (30-day metrics and logs, 7-day traces) |

An answer is acknowledged only after PostgreSQL commits it (SAV-1), so PostgreSQL plus MinIO is everything that must
survive.

## 2. VM and network requirements

- **OS:** Ubuntu 24.04 LTS (or another distribution with Docker Engine 27+ and the compose plugin).
- **Size (reference, NFR-1):** 16 vCPU, 48 GB RAM. Each app replica is limited to 4 vCPU / 8 GB; PostgreSQL gets
  4 GB shared buffers. The M9 load test (300 candidates, one workstation) used far less, but this sizing keeps one
  replica able to carry an exam alone during a restart.
- **Disks:** a system SSD of 200 GB or more for Docker volumes, and a **separate disk for backups**
  (`BACKUP_DIR`, at least 3× database + evidence size). Off-site copies are still required: a VM loss takes both disks.
- **Inbound firewall:** TCP 80 and 443. With live proctoring also TCP 7881 and UDP 50000-50100. Nothing else; SSH
  only from the operators' network.
- **DNS:** `A` records for `<domain>`, `files.<domain>`, `live.<domain>` and `grafana.<domain>` pointing at the VM.
- **Outbound:** Let's Encrypt (ACME) on 443, and the SMTP relay for alert e-mails.

## 3. First deployment

1. Install Docker Engine and the compose plugin, then clone the repository to `/opt/exam-platform`.
2. Prepare the backup disk. PostgreSQL inside the container runs as UID 999 and writes WAL and base backups there:
   ```bash
   sudo mkdir -p /srv/exam-backups/{postgres/base,postgres/wal,minio,metrics}
   sudo chown -R 999:999 /srv/exam-backups/postgres
   ```
3. Generate the environment file and fill in the SMTP relay (`ALERT_SMTP_*`):
   ```bash
   deploy/scripts/gen-prod-env.sh --domain exam.example.edu --acme-email ops@example.edu \
       --alert-to ops@example.edu --backup-dir /srv/exam-backups --public-ip 203.0.113.10
   ```
   Store a copy of `.env` in the organization's password manager. A restore cannot start the app without
   `JWT_SIGNING_KEY_PEM` and the database passwords.
4. Build the SPA and the app image:
   ```bash
   docker run --rm -v "$PWD/frontend:/app" -w /app node:22.21.1 sh -c 'corepack enable && pnpm install --frozen-lockfile && pnpm build'
   dc build app
   ```
5. Start everything and watch the app become healthy:
   ```bash
   dc up -d
   dc ps
   ```
6. Sign in at `https://<domain>` as `APP_BOOTSTRAP_ADMIN_EMAIL`, then replace that password through a reset link.
7. Sign in to Grafana at `https://grafana.<domain>` as `admin` with `GRAFANA_ADMIN_PASSWORD`. Open **Exam platform → Exam
   day**; every panel should show data within a minute.
8. Install the nightly backup (section 6) and run the first backup and a restore drill by hand.
9. Send a test alert: `dc exec alertmanager amtool alert add test severity=warn --alertmanager.url=http://localhost:9093`,
   and check that the e-mail arrives.

## 4. Exam-day checklist

**The day before**
- Exam day dashboard: two replicas serving, no firing alerts, disk at least 30 % free.
- Backups: "Hours since last backup" under 25 for `postgres-base` and `minio`; a restore drill passed this month.
- No upgrade is scheduled inside the exam window (NFR-5: no planned downtime during exams).

**From T0 − 60 minutes**
- Snapshots: the exam's snapshot job runs at `entry_opens_at − snapshot lead`; the Snapshots panel must show
  `failed = 0` (SNP-3).
- System checks start; WebSocket sessions rise.

**During the exam**
- Watch: Answer save ack p95 (NFR-2 target 300 ms), API 5xx, HEARTBEAT_LOST flags, outbox backlog.
- A firing alert e-mail names its runbook section (section 5).

**After hard close**
- Results release follows the exam's release mode. The retention purge runs nightly at 03:00 IST (PRV-2).

## 5. Alerts and what to do

Find any request in Grafana **Explore → Loki** with `{service="app"} | attempt_id="<uuid>"`. The `trace_id` field
links to the full trace in Tempo: HTTP request, database and Kafka consumers.

### App replica down (`AppReplicaDown`, `AppReplicasMissing`)
Candidates on that replica reconnect to the other one within seconds, with no takeover flag (F7).
1. `dc ps app` and `dc logs --tail 200 app`. An `OutOfMemoryError` exits the JVM on purpose; Docker restarts it.
2. If a replica does not come back: `dc up -d --no-deps app` (keeps the healthy replica running).

### Slow saves (`SaveLatencyHigh`)
1. Exam day dashboard: is the DB pool waiting (`DB pool per replica`), PostgreSQL connections near max, or a replica down?
2. Check slow statements: `dc logs postgres | grep duration` (statements over 500 ms are logged).
3. Browsers keep unsent answers in IndexedDB and retry, so slowness does not lose answers (SAV-2).

### Server errors (`ServerErrors`)
Loki: `{service="app", level="ERROR"}`. Follow the trace. Problem responses carry a stable `code` (ARCHITECTURE §6.1).

### Heartbeat-lost spike (`HeartbeatLostSpike`)
Many candidates losing heartbeats at the same moment is almost always infrastructure: proxy, Redis, a replica
restart or the campus network. Tell the reviewers before they act on those flags. Flags never change scores or attempt
state (FLG-4); reviewers can dismiss them with a reason (REV-6).

### Snapshot failures (`SnapshotFailures`)
The exam's snapshot status lists the failed candidates with reasons. Fix the cause (usually an invalid pool), then
the examiner presses Retry (SNP-3). Candidates without a snapshot also get one on demand at the System Check (F22).

### Kafka down (`OutboxBacklog`, `ConsumerLag`)
Exam taking continues. Grading, audit, alerts and reviews wait in the outbox and drain in order (ARCHITECTURE §7.3).
`dc ps kafka`, `dc logs kafka`, then `dc up -d kafka`. The backlog should fall within a minute of recovery.

### PostgreSQL down (`PostgresDown`)
Saves fail; browsers buffer answers and retry. Starts return 503. On recovery the auto-submit scheduler catches up,
honouring the 5 s grace by receipt time only (§7.3). `dc logs postgres`; if the disk is full, free space first.

### Redis down (`RedisDown`, `RedisMemoryHigh`)
Degraded mode: locks and snapshots fall back to PostgreSQL (F8). `dc up -d redis`. Redis runs with `noeviction`: at
full memory writes fail, so raise `--maxmemory` in `docker-compose.yml` rather than switching the policy.

### Disk space (`DiskSpaceLow`)
Largest consumers: `docker system df -v`. Never delete files under `pg-data` or the WAL archive by hand; old base backups
and WAL are pruned by `backup.sh`. Container logs rotate at 5 × 50 MB per container.

### Backups (`BackupStale`, `BackupNeverRan`, `WalArchivingFailing`)
See section 6. `WalArchivingFailing` is urgent: unarchived WAL accumulates in `pg_wal` and fills the system disk.
Check the backup disk is mounted and writable by UID 999: `dc exec postgres touch /backups/wal/.probe`.

## 6. Backups

**What and when**
- **PostgreSQL:** every completed WAL segment is archived to `$BACKUP_DIR/postgres/wal` (at least every 60 s), plus a
  nightly base backup. Recovery point: at most about a minute of committed data on a total disk loss. Recovery is
  possible to any moment since the oldest kept base backup (7 days by default, `BACKUP_KEEP_DAYS`).
- **MinIO:** nightly mirror of the `evidence` and `reports` buckets to `$BACKUP_DIR/minio`. The mirror follows deletions,
  so retention purges and erasures reach it at the next run.
- **Off-site:** set `BACKUP_OFFSITE_CMD` in `.env`, for example `rclone sync /srv/exam-backups remote:exam-backups`.

**Install the nightly job** (root's crontab, 02:30 server time, before the 03:00 IST retention purge):
```
30 2 * * * cd /opt/exam-platform && deploy/scripts/backup.sh >> /var/log/exam-backup.log 2>&1
```

**Verify monthly:** `deploy/scripts/pg-restore.sh drill`. It restores the newest base backup plus WAL into a throwaway
container without network, then checks row counts, the newest answer and the audit chain's links and head. It touches
nothing in the running stack. A pass is reported to Grafana as `restore-drill`.

**Privacy note (DPDP).** Database backups still contain data that was erased or purged after they were taken, for at
most `BACKUP_KEEP_DAYS` + 1 days. After that the oldest base backup and its WAL are deleted. A restore re-introduces
erased data, so after any restore re-run the completed erasure requests (admin → Privacy requests).

## 7. Restore

Decide what you need first:
- **Lost or corrupted database (disk failure, bad migration):** restore to the end of the archive. Nothing committed
  more than about a minute before the failure is lost.
- **Logical damage (a wrong bulk change):** restore to a moment just before it with `--target-time`. Everything after that
  moment is lost, so take this decision with the exam owners.

Steps:
1. Announce the outage. If an exam is running, its candidates keep answering into IndexedDB and flush after the
   restore. They lose nothing that was acknowledged before the restore point.
2. Restore (stops the app and PostgreSQL, keeps a copy of the current data volume as `examplatform_pg-data-pre-restore-<ts>`):
   ```bash
   deploy/scripts/pg-restore.sh restore --confirm                                   # end of archive
   deploy/scripts/pg-restore.sh restore --target-time '2026-11-28 09:30:00+00' --confirm
   ```
   The script verifies the audit chain links before starting the app again.
3. **Kafka after a point-in-time restore.** Kafka still holds events, and consumer offsets, from after the restore
   point. Rewind every consumer group to the restore time so the database-side effects are replayed. Consumers are
   idempotent (`ProcessedEventGuard`), so a replay is safe:
   ```bash
   dc stop app
   for g in $(dc exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --list); do
     dc exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --group "$g" \
       --reset-offsets --all-topics --to-datetime 2026-11-28T09:25:00.000 --execute
   done
   dc up -d --no-deps app
   ```
   Use a time a few minutes before the restore target. If Kafka itself was lost, start it empty; the topics are
   recreated on startup and unpublished outbox rows are sent again. Events already published before the loss can be
   re-sent by clearing `published_at` for outbox rows newer than the restore target minus a margin. This is the only
   sanctioned direct write to `infra.outbox_events`.
4. Restore MinIO objects if they were lost: `mc mirror /srv/exam-backups/minio/evidence <alias>/evidence` (same for
   `reports`) from the `minio-init` container.
5. Verify the audit chain: admin → Audit → Verify (`POST /api/admin/audit/verify`), which recomputes every hash.
6. Re-run completed erasure requests (section 6, privacy note).
7. When everything checks out, delete the `pre-restore` volume: `docker volume rm examplatform_pg-data-pre-restore-<ts>`.

Redis needs no restore: caches warm lazily and locks fall back to PostgreSQL (F8).

## 8. Upgrades

```bash
git pull
docker run --rm -v "$PWD/frontend:/app" -w /app node:22.21.1 sh -c 'corepack enable && pnpm install --frozen-lockfile && pnpm build'
deploy/scripts/rolling-upgrade.sh
```

`rolling-upgrade.sh` builds the image, starts two new replicas next to the old ones, waits until they are healthy,
then stops the old replicas gracefully. Clients reconnect without a takeover flag (F7), so it causes no downtime. The
SPA files change in place; browsers load them on the next navigation.

- Flyway migrates on the first new replica while old replicas still serve, so every release's migrations must work with
  the previous release's code (add first, remove in a later release).
- Upgrade the infrastructure images (PostgreSQL minor, Redis, Kafka, Caddy, observability) outside exam windows:
  `dc pull <service> && dc up -d <service>`.
- Never upgrade inside an exam window, even though the app upgrade is rolling (NFR-5).

**Security re-check before each release** (docs/SECURITY-REVIEW.md):
```bash
docker run --rm -v /var/run/docker.sock:/var/run/docker.sock aquasec/trivy:0.76.1 image \
    --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed examplatform/app:prod
(cd frontend && corepack pnpm audit --prod)
curl -sI https://<domain>/ | grep -iE 'strict-transport|content-security|x-content-type'
curl -s -o /dev/null -w '%{http_code}\n' https://<domain>/internal/livekit/webhook    # expect 404
```

## 9. Secrets

All secrets live in `.env` (mode 600) on the VM and in the password manager.

| Secret | Rotation | Effect |
|---|---|---|
| `JWT_SIGNING_KEY_PEM` | Generate a new pair (as in `gen-prod-env.sh`), then `rolling-upgrade.sh --no-build` | Every session ends; users sign in again. Never during an exam. |
| `DB_APP_PASSWORD`, `DB_OWNER_PASSWORD` | `ALTER ROLE ... PASSWORD` as `postgres`, update `.env`, then rolling upgrade | None if done in this order |
| `REDIS_PASSWORD` | Update `.env`, `dc up -d redis redis-exporter`, then rolling upgrade | Brief degraded mode (F8) |
| `MINIO_APP_SECRET_KEY` | Update `.env`, `dc up -d minio-init` (re-applies the user), then rolling upgrade | Uploads fail until the app restarts |
| `GRAFANA_ADMIN_PASSWORD` | `dc exec grafana grafana cli admin reset-admin-password <new>` and update `.env` | None |
| `LIVEKIT_API_*` | Update `.env`, `dc up -d livekit`, then rolling upgrade | Live video reconnects |

## 10. Known limits of the single-VM deployment

- **The VM is a single point of failure.** App replicas survive each other, but a VM, disk or host-network failure
  stops the platform until it is restored on a new VM from backups (section 7). Plan a recovery time of hours, not
  minutes. Running exams continue offline in the browser (answers buffered) only for short outages.
- Kafka is one broker (replication factor 1); its loss is covered by the outbox (section 7).
- LiveKit runs without TURN/TLS, so candidates on networks that block UDP and TCP 7881 cannot stream video. The exam
  itself is unaffected (LIV-6). Enable LiveKit's TURN with a certificate before relying on live proctoring for such
  networks.
- Capacity was measured on one workstation (docs/P1-ACCEPTANCE.md); repeat `load-tests/` on the production VM before
  the first large exam.
