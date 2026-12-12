#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

if [[ -f ".env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source ".env"
  set +a
fi

if [[ ! -d ".venv" ]]; then
  echo "ERROR: Python virtual environment (.venv) not found."
  echo "Run: python3.12 -m venv .venv && source .venv/bin/activate && pip install -r requirements.txt"
  exit 1
fi

# shellcheck disable=SC1091
source ".venv/bin/activate"

HOST="${SENTRA_HOST:-0.0.0.0}"
PORT="${SENTRA_PORT:-8000}"

echo "Starting SENTRA Local Prototype Server on ${HOST}:${PORT}..."
echo "Tip: Find this laptop's LAN IP with: hostname -I"
exec uvicorn main:app --host "$HOST" --port "$PORT" --ws-ping-interval 20 --ws-ping-timeout 20
