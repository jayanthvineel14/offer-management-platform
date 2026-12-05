#!/usr/bin/env bash
# Builds and starts the whole stack, then waits until every container reports healthy.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."

if ! docker compose version >/dev/null 2>&1; then
  echo "Docker Compose v2 is required (docker compose ...)." >&2
  exit 1
fi

docker compose up --build --detach --wait --wait-timeout "${WAIT_TIMEOUT:-300}"

cat <<'INFO'

Stack is up:
  Web app            http://localhost:8080 (decision runs at /runs)
  Offer API          http://localhost:8081/api/v1/offers
  Offer health       http://localhost:8081/actuator/health
  Engine health      http://localhost:8083/healthz
  Worker metrics     http://localhost:8082/metrics
  Mock MC state      http://localhost:9090/admin/state?rows=none

Try: scripts/demo-publish.sh, then scripts/demo-decision-run.sh
INFO
