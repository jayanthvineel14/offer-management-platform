#!/usr/bin/env bash
# Runs the same checks as CI for whichever toolchains are installed.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
skipped=()

section() { printf '\n== %s\n' "$1"; }

if command -v go >/dev/null 2>&1; then
  section "sync-worker (go vet, gofmt, go test -race)"
  (
    cd "$root/services/sync-worker"
    go vet ./...
    unformatted=$(gofmt -l .)
    if [[ -n "$unformatted" ]]; then
      echo "gofmt needed for:"
      echo "$unformatted"
      exit 1
    fi
    go test -race ./...
  )
else
  skipped+=("go")
fi

if command -v mvn >/dev/null 2>&1; then
  section "offer-service (mvn verify)"
  (cd "$root/services/offer-service" && mvn -B verify)
else
  skipped+=("maven")
fi

if command -v mvn >/dev/null 2>&1; then
  section "decision-engine (mvn verify, benchmark smoke run)"
  (
    cd "$root/services/decision-engine"
    mvn -B verify
    THREADS="1 2" ENGINE_JAR="$PWD/target/decision-engine.jar" "$root/scripts/benchmark-decision-engine.sh" 50000
  )
fi

if command -v npm >/dev/null 2>&1; then
  section "web (npm ci, format check, tests, build)"
  (
    cd "$root/web"
    npm ci --no-audit --no-fund
    npm run format:check
    npm test -- --watch=false
    npm run build
  )
else
  skipped+=("npm")
fi

if command -v shellcheck >/dev/null 2>&1; then
  section "scripts (shellcheck)"
  shellcheck "$root"/scripts/*.sh
else
  skipped+=("shellcheck")
fi

if command -v docker >/dev/null 2>&1; then
  section "docker compose config"
  (cd "$root" && docker compose config --quiet)
else
  skipped+=("docker")
fi

if (( ${#skipped[@]} > 0 )); then
  printf '\nSkipped (tool not installed): %s\n' "${skipped[*]}"
fi
echo "All available checks passed."
