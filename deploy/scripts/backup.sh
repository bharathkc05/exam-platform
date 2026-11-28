#!/usr/bin/env bash
# Nightly backup for the single-VM deployment (docs/RUNBOOK.md "Backups", AD-24). Run from cron or a systemd timer
# on the VM, from the repository root:
#
#   30 2 * * *  cd /opt/exam-platform && deploy/scripts/backup.sh >> /var/log/exam-backup.log 2>&1
#
# 1. PostgreSQL base backup (pg_basebackup, compressed tar with its WAL) into $BACKUP_DIR/postgres/base/<ts>.
#    WAL segments are archived continuously by PostgreSQL itself (deploy/compose.prod.yml), so base + WAL give
#    point-in-time recovery to any moment since the oldest kept base backup.
# 2. Keeps BACKUP_KEEP_DAYS (default 7) of base backups, never fewer than 2, and removes WAL older than the oldest.
# 3. Mirrors the MinIO buckets (evidence, reports) into $BACKUP_DIR/minio. The mirror follows deletions, so retention
#    purges and erasures (PRV-2, PRV-3) reach the copy at the next run.
# 4. Runs BACKUP_OFFSITE_CMD if set (for example: rclone sync "$BACKUP_DIR" remote:exam-backups). Without an
#    off-site copy, losing the VM's disks loses the backups too.
# 5. Writes exam_backup_last_success_timestamp_seconds{kind} for node-exporter, which BackupStale alerts on.
set -euo pipefail
export MSYS_NO_PATHCONV=1

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root"
set -a; . ./.env; set +a
: "${BACKUP_DIR:?BACKUP_DIR must be set in .env}"
read -r -a compose <<< "docker compose ${COMPOSE_FILES:--f docker-compose.yml -f deploy/compose.prod.yml}"
keep_days="${BACKUP_KEEP_DAYS:-7}"
ts="$(date -u +%Y%m%dT%H%M%SZ)"
metrics_dir="$BACKUP_DIR/metrics"
mkdir -p "$metrics_dir" "$BACKUP_DIR/postgres/base" "$BACKUP_DIR/postgres/wal" "$BACKUP_DIR/minio"

log() { echo "$(date -u +%FT%TZ) backup: $*"; }

# Atomically publishes one success metric for node-exporter's textfile collector.
success_metric() {
  local kind="$1" bytes="$2" file="$metrics_dir/exam_backup_${1//-/_}.prom"
  cat > "$file.tmp" <<EOF
# HELP exam_backup_last_success_timestamp_seconds Unix time of the last successful backup step.
# TYPE exam_backup_last_success_timestamp_seconds gauge
exam_backup_last_success_timestamp_seconds{kind="$kind"} $(date -u +%s)
# HELP exam_backup_last_size_bytes Size of the last successful backup step.
# TYPE exam_backup_last_size_bytes gauge
exam_backup_last_size_bytes{kind="$kind"} $bytes
EOF
  mv "$file.tmp" "$file"
}

# --- 1. PostgreSQL base backup -----------------------------------------------------------------------------------
log "PostgreSQL base backup $ts"
"${compose[@]}" exec -T postgres pg_basebackup -U postgres -D "/backups/base/$ts" -Ft -z -X stream \
  --checkpoint=fast --label="exam-$ts"
# The first WAL segment this backup needs, for pruning older WAL later.
"${compose[@]}" exec -T postgres sh -c \
  "tar -xzOf /backups/base/$ts/base.tar.gz backup_label | sed -n 's/^START WAL LOCATION: .*(file \(.*\))$/\1/p' \
   > /backups/base/$ts/START_WAL && test -s /backups/base/$ts/START_WAL"
"${compose[@]}" exec -T postgres sh -c "cd /backups/base/$ts && sha256sum base.tar.gz pg_wal.tar.gz > SHA256SUMS"
base_bytes="$(du -sb "$BACKUP_DIR/postgres/base/$ts" | cut -f1)"
success_metric postgres-base "$base_bytes"
log "base backup done ($base_bytes bytes)"

# --- 2. Retention ----------------------------------------------------------------------------------------------------
mapfile -t bases < <(find "$BACKUP_DIR/postgres/base" -mindepth 1 -maxdepth 1 -type d -name '20*' | sort)
if (( ${#bases[@]} > 2 )); then
  cutoff="$(date -u -d "-$keep_days days" +%Y%m%dT%H%M%SZ 2>/dev/null || date -u -v-"$keep_days"d +%Y%m%dT%H%M%SZ)"
  for ((i = 0; i < ${#bases[@]} - 2; i++)); do
    name="$(basename "${bases[$i]}")"
    if [[ "$name" < "$cutoff" ]]; then
      log "removing base backup $name (older than $keep_days days)"
      "${compose[@]}" exec -T postgres rm -rf "/backups/base/$name"
    fi
  done
fi
oldest="$(find "$BACKUP_DIR/postgres/base" -mindepth 1 -maxdepth 1 -type d -name '20*' | sort | head -1)"
if [[ -n "$oldest" && -s "$oldest/START_WAL" ]]; then
  start_wal="$(tr -d '[:space:]' < "$oldest/START_WAL")"
  log "removing archived WAL older than $start_wal"
  "${compose[@]}" exec -T postgres pg_archivecleanup /backups/wal "$start_wal"
fi

# --- 3. Object storage mirror ----------------------------------------------------------------------------------------
log "mirroring MinIO buckets"
"${compose[@]}" run --rm --no-deps -T -v "$BACKUP_DIR/minio:/backup" --entrypoint sh minio-init -c '
  set -e
  mc alias set src http://minio:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" > /dev/null
  for bucket in evidence reports; do
    mkdir -p "/backup/$bucket"
    mc mirror --overwrite --remove --quiet "src/$bucket" "/backup/$bucket"
  done'
success_metric minio "$(du -sb "$BACKUP_DIR/minio" | cut -f1)"

# --- 4. Off-site copy ------------------------------------------------------------------------------------------------
if [[ -n "${BACKUP_OFFSITE_CMD:-}" ]]; then
  log "off-site copy"
  bash -c "$BACKUP_OFFSITE_CMD"
  success_metric offsite "$(du -sb "$BACKUP_DIR" | cut -f1)"
else
  log "BACKUP_OFFSITE_CMD not set: backups exist only on this VM"
fi
log "done"
