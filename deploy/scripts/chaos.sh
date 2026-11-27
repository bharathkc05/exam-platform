#!/usr/bin/env bash
# Chaos drill for exam day (PRD F7, F8, NFR-1, NFR-3, NFR-5; P1 acceptance 17). Run it while
# load-tests/autosave-steady.js runs with CHAOS=1. Every step is timed from now:
#   +5 min   kill one app replica, bring it back after 60 s (F7: clients reconnect, nothing acked is lost)
#   +10 min  restart Redis (F8: saves keep working, sessions and the fan-out recover)
#   +15 min  stop Kafka for 60 s (outbox keeps every event and relays it afterwards, in order)
# Afterwards it waits until the outbox has drained and reports what it saw. The k6 thresholds decide pass/fail:
# lost_acked_saves must stay 0.
set -euo pipefail

compose=(docker compose -f docker-compose.yml -f deploy/compose.loadtest.yml)
step_gap="${CHAOS_STEP_SECONDS:-300}"

log() { printf '%s  %s\n' "$(date -u +%H:%M:%S)" "$*"; }

psql_count() {
  "${compose[@]}" exec -T postgres psql -U postgres -d exam -tAc "$1" | tr -d '[:space:]'
}

app_replicas() { "${compose[@]}" ps -q app; }

log "chaos drill starting; steps every ${step_gap}s"
sleep "$step_gap"

victim="$(app_replicas | head -1)"
log "F7: killing app replica ${victim:0:12}"
docker kill "$victim" >/dev/null
sleep 60
docker start "$victim" >/dev/null
log "F7: replica restarted; waiting for readiness"
for _ in $(seq 1 60); do
  if docker exec "$victim" wget -qO- http://localhost:8080/actuator/health/readiness >/dev/null 2>&1; then
    log "F7: replica ready"
    break
  fi
  sleep 2
done
sleep "$step_gap"

log "F8: restarting Redis"
"${compose[@]}" restart redis >/dev/null
log "F8: Redis back"
sleep "$step_gap"

log "Outbox: stopping Kafka for 60 s"
"${compose[@]}" stop kafka >/dev/null
sleep 30
backlog="$(psql_count "SELECT count(*) FROM infra.outbox_events WHERE published_at IS NULL")"
log "Outbox: ${backlog} events waiting while Kafka is down"
sleep 30
"${compose[@]}" start kafka >/dev/null
log "Outbox: Kafka started; waiting for the backlog to drain"
for _ in $(seq 1 120); do
  backlog="$(psql_count "SELECT count(*) FROM infra.outbox_events WHERE published_at IS NULL")"
  if [[ "$backlog" == "0" ]]; then
    log "Outbox: drained"
    break
  fi
  sleep 5
done
if [[ "$backlog" != "0" ]]; then
  log "Outbox: ${backlog} events still unpublished after 10 minutes"
  exit 1
fi

dupes="$(psql_count "SELECT count(*) FROM (SELECT event_id FROM audit.audit_logs GROUP BY event_id HAVING count(*) > 1) d")"
log "Audit: ${dupes} duplicated audit rows (must be 0)"
[[ "$dupes" == "0" ]] || exit 1
log "chaos drill finished; check the k6 summary: lost_acked_saves must be 0"
