#!/bin/sh
# Creates buckets, lifecycle backstop and the least-privilege app user (ARCHITECTURE §6.5, AD-13).
# Idempotent: safe to re-run on every `docker compose up`.
set -eu

: "${MINIO_ROOT_USER:?}" "${MINIO_ROOT_PASSWORD:?}" "${MINIO_APP_ACCESS_KEY:?}" "${MINIO_APP_SECRET_KEY:?}"
export MC_CONFIG_DIR=/tmp/.mc

mc alias set local http://minio:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD"
mc mb -p local/evidence local/reports
mc anonymous set none local/evidence
mc anonymous set none local/reports

# DPDP backstop: evidence older than 200 days is deleted even if release never happens (PRD PRV-2).
mc ilm rule ls local/evidence --json | grep -q '"Days": *200' || mc ilm rule add --expire-days 200 local/evidence
mc ilm rule ls local/reports --json | grep -q '"jplag/"' || mc ilm rule add --expire-days 400 --prefix jplag/ local/reports
# DPDP exports hold personal data: downloadable for 30 days, then gone (PRD PRV-3).
mc ilm rule ls local/reports --json | grep -q '"privacy-exports/"' || mc ilm rule add --expire-days 30 --prefix privacy-exports/ local/reports

mc admin user add local "$MINIO_APP_ACCESS_KEY" "$MINIO_APP_SECRET_KEY"
mc admin policy create local app-rw /init/app-policy.json
mc admin policy attach local app-rw --user "$MINIO_APP_ACCESS_KEY" || true
echo "minio-init complete"
