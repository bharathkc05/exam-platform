#!/bin/sh
# Read-only monitoring role for postgres-exporter (profile "observability"): pg_monitor only, no table access.
# Runs on first initialization; it is idempotent, so an existing database gets the role with
#   docker compose exec postgres sh /docker-entrypoint-initdb.d/01-monitor.sh
set -eu

if [ -z "${DB_MONITOR_PASSWORD:-}" ]; then
  echo "DB_MONITOR_PASSWORD not set; skipping exam_monitor role"
  exit 0
fi

psql -v ON_ERROR_STOP=1 \
     --username "${POSTGRES_USER:-postgres}" \
     --dbname "${POSTGRES_DB:-exam}" \
     -v monitor_pw="$DB_MONITOR_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE exam_monitor LOGIN PASSWORD %L', :'monitor_pw')
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'exam_monitor') \gexec
SELECT format('ALTER ROLE exam_monitor LOGIN PASSWORD %L', :'monitor_pw') \gexec
GRANT pg_monitor TO exam_monitor;
GRANT CONNECT ON DATABASE :"DBNAME" TO exam_monitor;
ALTER ROLE exam_monitor SET timezone = 'UTC';
SQL
