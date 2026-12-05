#!/usr/bin/env bash
# Generates a synthetic customer snapshot and times the decision engine on it.
#
#   scripts/benchmark-decision-engine.sh [CUSTOMERS]      default 6000000
#
# Environment:
#   THREADS     worker thread counts to time, space separated (default: "1 <cpu count>")
#   HEAP        JVM maximum heap for the runs (default 512m)
#   SEED        generator seed (default 42)
#   WORK_DIR    where the snapshot and outputs go (default: a new temp directory, removed afterwards)
#   ENGINE_JAR  use this jar instead of compiling the sources with javac
#
# Every run writes its outputs to its own directory; the script fails if two
# runs with different thread counts produce different bytes.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
customers="${1:-6000000}"
cpus="$(getconf _NPROCESSORS_ONLN)"
threads_list="${THREADS:-1 $cpus}"
heap="${HEAP:-512m}"
seed="${SEED:-42}"

for tool in java sha256sum; do
  command -v "$tool" >/dev/null 2>&1 || { echo "This script needs $tool on the PATH." >&2; exit 1; }
done

if [[ -n "${WORK_DIR:-}" ]]; then
  work="$WORK_DIR"
  mkdir -p "$work"
else
  work="$(mktemp -d)"
  trap 'rm -rf "$work"' EXIT
fi

if [[ -n "${ENGINE_JAR:-}" ]]; then
  classpath="$ENGINE_JAR"
else
  command -v javac >/dev/null 2>&1 || { echo "Set ENGINE_JAR or install a JDK with javac." >&2; exit 1; }
  rm -rf "$work/classes"
  mapfile -t sources < <(find "$root/services/decision-engine/src/main/java" -name '*.java')
  javac --release 17 -d "$work/classes" "${sources[@]}"
  classpath="$work/classes"
fi

engine() {
  java -Xmx"$heap" -cp "$classpath" dev.vineel.decisioning.cli.Main "$@"
}

snapshot="$work/customers-$customers-$seed.csv.gz"
if [[ ! -f "$snapshot" || ! -f "$snapshot.control.json" ]]; then
  echo "== Generating $customers customers (seed $seed)"
  engine generate --customers "$customers" --seed "$seed" --as-of 2026-03-30 --out "$snapshot"
fi
echo "   snapshot: $(du -h "$snapshot" | cut -f1) compressed"

manifest="$root/services/decision-engine/examples/manifest.json"
reference=""
for threads in $threads_list; do
  out="$work/out-$threads"
  rm -rf "$out"
  echo "== Deciding with $threads thread(s), -Xmx$heap"
  engine run --manifest "$manifest" --snapshot "$snapshot" --out "$out" --threads "$threads"
  digest="$(cd "$out" && sha256sum -- * | sha256sum | cut -d' ' -f1)"
  echo "   outputs sha256: $digest"
  if [[ -z "$reference" ]]; then
    reference="$digest"
  elif [[ "$digest" != "$reference" ]]; then
    echo "Outputs differ between thread counts." >&2
    exit 1
  fi
done

echo "== Machine"
echo "   CPUs: $cpus ($(grep -m1 'model name' /proc/cpuinfo 2>/dev/null | cut -d: -f2- | sed 's/^ *//' || echo unknown))"
echo "   Memory: $(awk '/MemTotal/ {printf "%.1f GiB", $2 / 1048576}' /proc/meminfo 2>/dev/null || echo unknown)"
echo "   Java: $(java -version 2>&1 | grep -v '^Picked up' | head -1)"
echo "All runs produced identical outputs."
