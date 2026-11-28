#!/bin/sh
# Renders alertmanager.yml from the ALERT_* environment variables, then starts Alertmanager.
# Values must not contain "|".
set -eu
sed -e "s|__ALERT_SMTP_SMARTHOST__|${ALERT_SMTP_SMARTHOST:-localhost:587}|" \
    -e "s|__ALERT_EMAIL_FROM__|${ALERT_EMAIL_FROM:-alerts@localhost}|" \
    -e "s|__ALERT_SMTP_USERNAME__|${ALERT_SMTP_USERNAME:-}|" \
    -e "s|__ALERT_EMAIL_TO__|${ALERT_EMAIL_TO:-ops@localhost}|" \
    /etc/alertmanager/alertmanager.yml.tmpl > /tmp/alertmanager.yml
exec /bin/alertmanager --config.file=/tmp/alertmanager.yml --storage.path=/alertmanager
