#!/usr/bin/env bash
# PostgreSQL restore from deploy/scripts/backup.sh output (docs/RUNBOOK.md "Restore", AD-24).
#
#   deploy/scripts/pg-restore.sh drill   [--base <ts>] [--target-time '2026-11-28 09:30:00+00']
#       Restores into a throwaway container with no network, replays archived WAL, then verifies the result:
#       row counts, the newest answer, and the audit chain's links and head. Nothing in the running stack changes.
#       Run it monthly and after every change to the backup setup; success is reported as kind="restore-drill".
#
#   deploy/scripts/pg-restore.sh restore [--base <ts>] [--target-time ...] --confirm
#       Disaster recovery: stops app and postgres, copies the current data volume aside
#       (<volume>-pre-restore-<ts>), restores the base backup into the data volume, replays WAL up to the target
#       (default: the end of the archive), then starts postgres and the app. Read the runbook first: Kafka consumer
#       offsets must be rewound after a point-in-time restore.
set -euo pipefail
export MSYS_NO_PATHCONV=1

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root"
set -a; . ./.env; set +a
: "${BACKUP_DIR:?BACKUP_DIR must be set in .env}"
read -r -a compose <<< "docker compose ${COMPOSE_FILES:--f docker-compose.yml -f deploy/compose.prod.yml}"
project="${COMPOSE_PROJECT_NAME:-examplatform}"
pg_image="postgres:16"

mode="${1:-}"; shift || true
base="" target_time="" confirm=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --base) base="$2"; shift 2 ;;
    --target-time) target_time="$2"; shift 2 ;;
    --confirm) confirm=1; shift ;;
    *) echo "unknown argument $1" >&2; exit 1 ;;
  esac
done
[[ "$mode" == drill || "$mode" == restore ]] || { sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'; exit 1; }

if [[ -z "$base" ]]; then
  base="$(find "$BACKUP_DIR/postgres/base" -mindepth 1 -maxdepth 1 -type d -name '20*' | sort | tail -1 | xargs -r basename)"
fi
[[ -n "$base" && -f "$BACKUP_DIR/postgres/base/$base/base.tar.gz" ]] || { echo "no base backup found" >&2; exit 1; }
log() { echo "$(date -u +%FT%TZ) pg-restore: $*"; }
log "mode=$mode base=$base target=${target_time:-end of archive}"

# Shell run inside a postgres:16 container that has /backups (read-only) and the target data directory mounted.
prepare_script='
set -eu
cd /backups/base/"$BASE"
sha256sum -c SHA256SUMS
rm -rf "$PGDATA"/* "$PGDATA"/.[!.]* 2>/dev/null || true
tar -xzf base.tar.gz -C "$PGDATA"
tar -xzf pg_wal.tar.gz -C "$PGDATA/pg_wal"
{
  echo "restore_command = '"'"'cp /backups/wal/%f %p'"'"'"
  echo "recovery_target_action = '"'"'promote'"'"'"
  if [ -n "$TARGET_TIME" ]; then echo "recovery_target_time = '"'"'$TARGET_TIME'"'"'"; fi
} >> "$PGDATA/postgresql.auto.conf"
touch "$PGDATA/recovery.signal"
chown -R postgres:postgres "$PGDATA"
chmod 700 "$PGDATA"
'

wait_promoted() { # $1: container id or name; then the command prefix that runs psql as postgres
  local container="$1"; shift
  for _ in $(seq 1 360); do
    if [[ "$(docker inspect -f '{{.State.Running}}' "$container" 2>/dev/null)" != true ]]; then
      echo "postgres stopped during recovery:" >&2
      docker logs --tail 20 "$container" >&2
      return 1
    fi
    if "$@" psql -U postgres -d exam -tAc "SELECT NOT pg_is_in_recovery()" 2>/dev/null | grep -q t; then
      return 0
    fi
    sleep 5
  done
  echo "recovery did not finish within 30 minutes" >&2
  return 1
}

verify_sql="
SELECT 'users', count(*) FROM identity.users
UNION ALL SELECT 'exams', count(*) FROM delivery.exams
UNION ALL SELECT 'attempts', count(*) FROM delivery.exam_attempts
UNION ALL SELECT 'answers', count(*) FROM delivery.answers
UNION ALL SELECT 'audit rows', count(*) FROM audit.audit_logs
UNION ALL SELECT 'outbox unpublished', count(*) FROM infra.outbox_events WHERE published_at IS NULL;
SELECT 'newest answer', coalesce(max(updated_at)::text, '-') FROM delivery.answers;
SELECT 'audit links broken', count(*) FROM (
  SELECT prev_hash, lag(hash) OVER (ORDER BY seq) AS previous FROM audit.audit_logs) x
 WHERE previous IS NOT NULL AND previous <> prev_hash;
SELECT 'audit head matches', coalesce((SELECT h.last_seq = (SELECT max(seq) FROM audit.audit_logs)
                                        AND h.last_hash = (SELECT hash FROM audit.audit_logs ORDER BY seq DESC LIMIT 1)
                                         FROM audit.chain_head h), true)::text;
"

check_verification() { # reads the verification output on stdin; fails on a broken chain
  local out; out="$(cat)"; echo "$out"
  echo "$out" | grep -q '^audit links broken|0$' || { echo "audit chain links are broken" >&2; return 1; }
  echo "$out" | grep -q '^audit head matches|true$' || { echo "audit chain head does not match" >&2; return 1; }
}

if [[ "$mode" == drill ]]; then
  name="exam-restore-drill-$$"
  cleanup() { docker rm -f "$name" > /dev/null 2>&1 || true; docker volume rm -f "$name" > /dev/null 2>&1 || true; }
  trap cleanup EXIT
  docker volume create "$name" > /dev/null
  docker run --rm --network none -v "$BACKUP_DIR/postgres:/backups:ro" -v "$name:/var/lib/postgresql/data" \
    -e PGDATA=/var/lib/postgresql/data -e BASE="$base" -e TARGET_TIME="$target_time" \
    --entrypoint sh "$pg_image" -c "$prepare_script"
  started="$(date +%s)"
  docker run -d --name "$name" --network none -v "$BACKUP_DIR/postgres:/backups:ro" \
    -v "$name:/var/lib/postgresql/data" --user postgres "$pg_image" \
    postgres -c archive_mode=off -c listen_addresses='' -c max_connections="${PG_MAX_CONNECTIONS:-200}" > /dev/null
  # Recovery refuses to start with max_connections below the primary's (200 in docker-compose.yml).
  wait_promoted "$name" docker exec "$name"
  log "recovered in $(( $(date +%s) - started )) s"
  docker exec "$name" psql -U postgres -d exam -tA -F '|' -c "$verify_sql" | check_verification
  metrics_dir="$BACKUP_DIR/metrics"; mkdir -p "$metrics_dir"
  printf '%s\n' \
    '# HELP exam_backup_last_success_timestamp_seconds Unix time of the last successful backup step.' \
    '# TYPE exam_backup_last_success_timestamp_seconds gauge' \
    "exam_backup_last_success_timestamp_seconds{kind=\"restore-drill\"} $(date -u +%s)" \
    > "$metrics_dir/exam_backup_restore_drill.prom.tmp"
  mv "$metrics_dir/exam_backup_restore_drill.prom.tmp" "$metrics_dir/exam_backup_restore_drill.prom"
  log "drill passed"
  exit 0
fi

# --- restore ------------------------------------------------------------------------------------------------------
(( confirm )) || { echo "restore replaces the live database; re-run with --confirm after reading the runbook" >&2; exit 1; }
volume="${project}_pg-data"
ts="$(date -u +%Y%m%dT%H%M%SZ)"
log "stopping app and postgres"
"${compose[@]}" stop app postgres
log "copying $volume to ${volume}-pre-restore-$ts"
docker volume create "${volume}-pre-restore-$ts" > /dev/null
docker run --rm --network none -v "$volume:/from:ro" -v "${volume}-pre-restore-$ts:/to" --entrypoint sh "$pg_image" \
  -c 'cp -a /from/. /to/'
log "restoring base backup into $volume"
docker run --rm --network none -v "$BACKUP_DIR/postgres:/backups:ro" -v "$volume:/var/lib/postgresql/data" \
  -e PGDATA=/var/lib/postgresql/data -e BASE="$base" -e TARGET_TIME="$target_time" \
  --entrypoint sh "$pg_image" -c "$prepare_script"
log "starting postgres; WAL replay runs before it accepts connections"
"${compose[@]}" up -d --no-deps postgres
wait_promoted "$("${compose[@]}" ps -q postgres)" "${compose[@]}" exec -T postgres
"${compose[@]}" exec -T postgres psql -U postgres -d exam -tA -F '|' -c "$verify_sql" | check_verification
log "starting the app"
"${compose[@]}" up -d --no-deps app
log "restore finished. Next: rewind Kafka consumer offsets (runbook), then verify the audit chain in the admin UI."
