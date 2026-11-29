#!/usr/bin/env bash
# Generates the production .env for one VM (docs/RUNBOOK.md, AD-24): random secrets, a fresh ES256 JWT key pair,
# and host names derived from the main domain. Run on the VM; the file is created with mode 600 and must never be
# committed (CLAUDE.md invariant 13). Refuses to overwrite an existing .env unless --force is given.
#
#   deploy/scripts/gen-prod-env.sh --domain exam.example.edu --acme-email ops@example.edu \
#       --alert-to ops@example.edu --backup-dir /srv/exam-backups [--public-ip 203.0.113.10] [--force]
#
# DNS: point <domain>, files.<domain>, live.<domain> and grafana.<domain> at the VM before the first start.
set -euo pipefail

usage() { sed -n '2,9p' "$0" | sed 's/^# \{0,1\}//'; exit 1; }

domain="" acme_email="" alert_to="" backup_dir="" public_ip="" force=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --domain) domain="$2"; shift 2 ;;
    --acme-email) acme_email="$2"; shift 2 ;;
    --alert-to) alert_to="$2"; shift 2 ;;
    --backup-dir) backup_dir="$2"; shift 2 ;;
    --public-ip) public_ip="$2"; shift 2 ;;
    --force) force=1; shift ;;
    *) usage ;;
  esac
done
[[ -n "$domain" && -n "$acme_email" && -n "$alert_to" && -n "$backup_dir" ]] || usage
[[ "$domain" =~ ^[a-z0-9.-]+$ ]] || { echo "domain must be lower-case host name" >&2; exit 1; }

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
env_file="$root/.env"
if [[ -f "$env_file" && $force -eq 0 ]]; then
  echo ".env already exists; pass --force to regenerate (this rotates every secret)" >&2
  exit 1
fi

secret() { openssl rand -hex 32; }
private_key="$(openssl ecparam -name prime256v1 -genkey -noout | openssl pkcs8 -topk8 -nocrypt)"
public_key="$(printf '%s\n' "$private_key" | openssl pkey -pubout)"
minio_app_secret="$(secret)"

umask 077
cat > "$env_file" <<EOF
# Production environment (generated $(date -u +%Y-%m-%dT%H:%M:%SZ)). Keep a copy in the password manager:
# without JWT_SIGNING_KEY_PEM and the database passwords a restore cannot start the app.
APP_DOMAIN=$domain
FILES_DOMAIN=files.$domain
LIVE_DOMAIN=live.$domain
GRAFANA_DOMAIN=grafana.$domain
CADDY_TLS=$acme_email
BACKUP_DIR=$backup_dir
APP_IMAGE=examplatform/app:prod

POSTGRES_SUPERUSER_PASSWORD=$(secret)
DB_OWNER_PASSWORD=$(secret)
DB_APP_PASSWORD=$(secret)
DB_MONITOR_PASSWORD=$(secret)
REDIS_PASSWORD=$(secret)
MINIO_ROOT_USER=minio-root
MINIO_ROOT_PASSWORD=$(secret)
MINIO_APP_ACCESS_KEY=exam-app
MINIO_APP_SECRET_KEY=$minio_app_secret
GRAFANA_ADMIN_PASSWORD=$(secret)

# First ADMIN, created on startup only while no ADMIN exists. Sign in once, then rotate it with a reset link.
APP_BOOTSTRAP_ADMIN_EMAIL=admin@$domain
APP_BOOTSTRAP_ADMIN_PASSWORD=$(secret)
# Shown in the DPDP notice (PRD §5.6 step 7): name or e-mail of the Grievance Officer.
APP_GRIEVANCE_CONTACT=the Grievance Officer at grievance@$domain

# Tracing: 10 % of requests are sampled; the trace context always propagates.
TRACING_SAMPLING_PROBABILITY=0.1

# Alerts by e-mail (Alertmanager). Fill in the SMTP relay before starting the observability profile.
ALERT_EMAIL_TO=$alert_to
ALERT_EMAIL_FROM=alerts@$domain
ALERT_SMTP_SMARTHOST=smtp.example.org:587
ALERT_SMTP_USERNAME=
ALERT_SMTP_PASSWORD=

# LiveKit (profile "live"): media needs the VM's public IP plus TCP 7881 and UDP 50000-50100 open.
LIVEKIT_NODE_IP=${public_ip:-127.0.0.1}
# PRD AUTH-9: Google sign-in. Create a "Web application" OAuth client in Google Cloud Console with the redirect URI
# https://<app domain>/api/auth/google/callback and paste its ID and secret here. Empty = no Google button.
GOOGLE_CLIENT_ID=
GOOGLE_CLIENT_SECRET=
LIVEKIT_API_KEY=exam-$(openssl rand -hex 4)
LIVEKIT_API_SECRET=$(openssl rand -hex 32)

JWT_SIGNING_KEY_PEM="$private_key
$public_key"
EOF
echo "Wrote $env_file (mode 600). Next: review the SMTP settings, then follow docs/RUNBOOK.md 'First deployment'."
