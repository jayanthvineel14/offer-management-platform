#!/usr/bin/env bash
# Stops the stack. Pass --volumes to also delete the database and worker state.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."

if [[ "${1:-}" == "--volumes" ]]; then
  docker compose down --volumes
else
  docker compose down
fi
