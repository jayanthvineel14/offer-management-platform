#!/usr/bin/env bash
# Stops the stack. Pass --volumes to also delete the database, worker state,
# and the decision engine's snapshot and run outputs.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."

if [[ "${1:-}" == "--volumes" ]]; then
  docker compose down --volumes
else
  docker compose down
fi
