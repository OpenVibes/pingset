#!/usr/bin/env bash
# Throwaway Pingset server with made-up data, for app layout checks and screenshots.
#   scripts/demo-server.sh [port] [bind]     (default 8851 on 127.0.0.1)
# Sign in as maya@example.com / demo-pass-123. Data lives in a temp folder, deleted on exit.
set -euo pipefail
cd "$(dirname "$0")/.."
PORT="${1:-8851}"; BIND="${2:-127.0.0.1}"
PY="${PINGSET_PY:-.venv/bin/python}"
DATA="$(mktemp -d)"
trap 'kill $PID 2>/dev/null; rm -rf "$DATA"' EXIT
PINGSET_DATA="$DATA" "$PY" -m pingset.cli serve --host "$BIND" --port "$PORT" --log-level warning &
PID=$!
for _ in $(seq 50); do curl -fs "http://127.0.0.1:$PORT/api/v1/health" >/dev/null && break; sleep 0.2; done
"$PY" scripts/seed_demo.py "http://127.0.0.1:$PORT"
echo "demo server on http://$BIND:$PORT (Ctrl-C to stop)"
wait $PID
