#!/usr/bin/env bash
# Stops the services started by scripts/start-all.sh.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
RUN_DIR="${RUN_DIR:-$ROOT/.run}"
shopt -s nullglob
for pidfile in "$RUN_DIR"/*.pid; do
  pid="$(cat "$pidfile")"
  if kill "$pid" 2>/dev/null; then echo "stopped $(basename "$pidfile" .pid) ($pid)"; fi
  rm -f "$pidfile"
done
