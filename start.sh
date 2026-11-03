#!/usr/bin/env bash
# start.sh — bring up the full real_debrid_vault stack
# Usage: ./start.sh

set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
VENV="$ROOT/.venv"

echo "real_debrid_vault — starting services"
echo ""

# ── Backend ────────────────────────────────────────────────────────────────────
echo "▶  Backend  (http://localhost:8766)"
run-logged --label rdv-backend --background \
  "$VENV/bin/uvicorn" real_debrid_vault.main:app \
  --host 0.0.0.0 --port 8766 \
  --reload --reload-dir "$ROOT/backend/src"

# ── Frontend ───────────────────────────────────────────────────────────────────
echo "▶  Frontend (http://localhost:3000)"
run-logged --label rdv-frontend --background \
  bash -c "cd '$ROOT/frontend' && npm run dev"

echo ""
echo "Logs: tail -f ~/.logs/rdv-backend_ts-latest.log"
echo "      tail -f ~/.logs/rdv-frontend_ts-latest.log"
echo ""
echo "Don't forget: serve_realdebrid  (rclone stream server on :8765)"
