#!/usr/bin/env bash
# Generates a local .env with random secrets and a fresh ES256 JWT key pair (CLAUDE.md invariant 13: secrets
# are never committed). Refuses to overwrite an existing .env unless --force is given.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
env_file="$root/.env"

if [[ -f "$env_file" && "${1:-}" != "--force" ]]; then
  echo ".env already exists; pass --force to regenerate" >&2
  exit 1
fi

secret() { openssl rand -hex 24; }

private_key="$(openssl ecparam -name prime256v1 -genkey -noout | openssl pkcs8 -topk8 -nocrypt)"
public_key="$(printf '%s\n' "$private_key" | openssl pkey -pubout)"

umask 077
# Pin local connection settings so machine-wide variables (e.g. another project's DB_URL or
# SPRING_PROFILES_ACTIVE) can never point this app elsewhere.
cat > "$env_file" <<EOF
SPRING_PROFILES_ACTIVE=local
DB_URL=jdbc:postgresql://localhost:5432/exam
DB_APP_USER=exam_app
DB_OWNER_USER=exam_owner
REDIS_HOST=localhost
REDIS_PORT=${REDIS_HOST_PORT:-6379}
REDIS_HOST_PORT=${REDIS_HOST_PORT:-6379}
KAFKA_BOOTSTRAP_SERVERS=localhost:9094
S3_INTERNAL_ENDPOINT=http://localhost:9000
S3_PUBLIC_ENDPOINT=http://localhost:9000
POSTGRES_SUPERUSER_PASSWORD=$(secret)
DB_OWNER_PASSWORD=$(secret)
DB_APP_PASSWORD=$(secret)
# Observability profile: read-only exporter role and the Grafana admin login (https://grafana.exam.localhost).
DB_MONITOR_PASSWORD=$(secret)
GRAFANA_ADMIN_PASSWORD=$(secret)
# Alertmanager SMTP password (compose secret); empty in dev, where alerts are only viewed in Grafana.
ALERT_SMTP_PASSWORD=
MINIO_ROOT_USER=minio-root
MINIO_ROOT_PASSWORD=$(secret)
MINIO_APP_ACCESS_KEY=exam-app
MINIO_APP_SECRET_KEY=$(secret)
S3_ACCESS_KEY=exam-app
# First ADMIN, created on startup only while no ADMIN exists (log in, then change it via a reset link).
APP_BOOTSTRAP_ADMIN_EMAIL=admin@exam.localhost
APP_BOOTSTRAP_ADMIN_PASSWORD=$(secret)
# LiveKit (profile "live"): the app signs join tokens with this key pair and verifies webhooks with it.
# PRD AUTH-9: Google sign-in. Create a "Web application" OAuth client in Google Cloud Console with the redirect URI
# https://<app domain>/api/auth/google/callback and paste its ID and secret here. Empty = no Google button.
GOOGLE_CLIENT_ID=
GOOGLE_CLIENT_SECRET=
LIVEKIT_API_KEY=exam-$(openssl rand -hex 4)
LIVEKIT_API_SECRET=$(openssl rand -hex 32)
LIVEKIT_PUBLIC_URL=ws://localhost:7880
APP_LIVE_ORIGIN=ws://localhost:7880
LIVEKIT_WEBHOOK_URL=http://host.docker.internal:8080/internal/livekit/webhook
JWT_SIGNING_KEY_PEM="$private_key
$public_key"
EOF
# The app reads S3_SECRET_KEY; keep it equal to the MinIO app user's secret.
grep '^MINIO_APP_SECRET_KEY=' "$env_file" | sed 's/^MINIO_APP_SECRET_KEY=/S3_SECRET_KEY=/' >> "$env_file"

echo "Wrote $env_file"
echo "For a locally run app:  set -a; source .env; set +a; cd backend && ./gradlew bootRun --args='--spring.profiles.active=local'"
