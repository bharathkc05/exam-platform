#!/usr/bin/env bash
# Zero-downtime app upgrade on the single VM (PRD NFR-5, docs/RUNBOOK.md "Upgrades"). Docker Compose has no rolling
# update, so this script does it by hand:
#   1. builds the new image (skip with --no-build when APP_IMAGE was pulled from a registry),
#   2. starts two new replicas next to the two old ones and waits until both report healthy,
#   3. stops the old replicas gracefully (server.shutdown=graceful; WebSocket clients reconnect, F7),
#   4. scales back to two.
# Flyway runs on the first new replica, while old replicas still serve: migrations must stay backward compatible
# with the previous release (expand first, contract in a later release).
set -euo pipefail
export MSYS_NO_PATHCONV=1

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root"
set -a; . ./.env; set +a
read -r -a compose <<< "docker compose ${COMPOSE_FILES:--f docker-compose.yml -f deploy/compose.prod.yml}"
log() { echo "$(date -u +%FT%TZ) upgrade: $*"; }

if [[ "${1:-}" != "--no-build" ]]; then
  log "building ${APP_IMAGE:-examplatform/app:prod}"
  "${compose[@]}" build app
fi

mapfile -t old < <("${compose[@]}" ps -q app)
(( ${#old[@]} > 0 )) || { echo "no running app replicas; use 'up -d' for a first start" >&2; exit 1; }
log "old replicas: ${#old[@]}"

"${compose[@]}" up -d --no-deps --no-recreate --scale app=$(( ${#old[@]} + 2 )) app
mapfile -t all < <("${compose[@]}" ps -q app)
new=()
for id in "${all[@]}"; do
  [[ " ${old[*]} " == *" $id "* ]] || new+=("$id")
done
log "new replicas: ${#new[@]}; waiting for health"

deadline=$(( $(date +%s) + 300 ))
for id in "${new[@]}"; do
  until [[ "$(docker inspect -f '{{.State.Health.Status}}' "$id")" == healthy ]]; do
    if (( $(date +%s) > deadline )); then
      log "new replica $id not healthy after 5 minutes; removing new replicas, old ones keep serving"
      docker rm -f "${new[@]}" > /dev/null
      exit 1
    fi
    sleep 5
  done
done

log "new replicas healthy; stopping old replicas"
docker stop -t 45 "${old[@]}" > /dev/null
docker rm "${old[@]}" > /dev/null
"${compose[@]}" up -d --no-deps --no-recreate --scale app=2 app
log "done: $("${compose[@]}" ps app --format '{{.Name}} {{.Status}}' | tr '\n' ';')"
