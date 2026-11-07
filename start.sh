#!/usr/bin/env bash
set -euo pipefail
umask 077
export PYDANTIC_AI_NO_BANNER=1

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"
PYTHON="$ROOT/.venv/bin/python"
if [[ ! -x "$PYTHON" || ! -x "$ROOT/apps/web/node_modules/.bin/next" ]]; then
  printf '%s\n' 'Install dependencies with uv sync --all-packages and (cd apps/web && npm ci).' >&2
  exit 1
fi
if ! command -v temporal >/dev/null 2>&1; then
  printf '%s\n' 'Install the Temporal CLI for the persistent local development service.' >&2
  exit 1
fi

OWNED_PIDS=()
cleanup() {
  if [[ ${#OWNED_PIDS[@]} -eq 0 ]]; then return; fi
  for pid in "${OWNED_PIDS[@]}"; do kill -TERM "$pid" 2>/dev/null || true; done
  local deadline=$((SECONDS + 10))
  while (( SECONDS < deadline )); do
    local running=0
    for pid in "${OWNED_PIDS[@]}"; do
      if kill -0 "$pid" 2>/dev/null; then running=1; fi
    done
    if [[ $running -eq 0 ]]; then break; fi
    sleep 0.2
  done
  for pid in "${OWNED_PIDS[@]}"; do kill -KILL "$pid" 2>/dev/null || true; done
  for pid in "${OWNED_PIDS[@]}"; do wait "$pid" 2>/dev/null || true; done
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
export VAULT_BUILD_REVISION="${VAULT_BUILD_REVISION:-$(git rev-parse --short=12 HEAD 2>/dev/null || printf dev)}"
read -r VAULT_API_PORT VAULT_FRONTEND_PORT VAULT_TEMPORAL_HOST VAULT_TEMPORAL_PORT VAULT_TEMPORAL_UI_PORT VAULT_TEMPORAL_NAMESPACE < <("$PYTHON" - <<'PYCONFIG'
from real_debrid_vault.config import get_settings
from real_debrid_vault.temporal.client import TemporalSettings
app = get_settings()
settings = TemporalSettings()
host, port = settings.address.rsplit(":", 1)
if host not in {"127.0.0.1", "localhost"} or not 1 <= int(port) <= 65535:
    raise SystemExit("Local startup requires a loopback Temporal address")
ports = (app.server_port, app.frontend_port, int(port), settings.ui_port)
if len(set(ports)) != len(ports):
    raise SystemExit("API, frontend, Temporal RPC and Temporal UI ports must differ")
print(app.server_port, app.frontend_port, host, port, settings.ui_port, settings.namespace)
PYCONFIG
)

# Refuse a second launcher before running migrations or starting any services.
"$PYTHON" - "$VAULT_API_PORT" "$VAULT_FRONTEND_PORT" <<'PY'
import socket, sys
ports = tuple(map(int, sys.argv[1:]))
for port in ports:
    try:
        with socket.socket() as listener:
            listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            listener.bind(("127.0.0.1", port))
    except OSError as exc:
        raise SystemExit(f"Port {port} is unavailable. Stop the existing service before starting Vault: {exc}") from None
PY

# This is the explicit development schema cutover. The migration preserves OAuth credentials.
(cd "$ROOT/apps/backend-python" && "$PYTHON" -m alembic upgrade head)

if ! "$PYTHON" - "$VAULT_TEMPORAL_HOST" "$VAULT_TEMPORAL_PORT" <<'PY'
import socket, sys
try:
    with socket.create_connection((sys.argv[1], int(sys.argv[2])), timeout=1):
        pass
except OSError:
    raise SystemExit(1)
PY
then
  mkdir -p "$ROOT/.local/temporal"
  temporal server start-dev --ip 127.0.0.1 --port "$VAULT_TEMPORAL_PORT" \
    --ui-ip 127.0.0.1 --ui-port "$VAULT_TEMPORAL_UI_PORT" --namespace "$VAULT_TEMPORAL_NAMESPACE" \
    --db-filename "$ROOT/.local/temporal/temporal.db" --ui-disable-news-fetch &
  OWNED_PIDS+=("$!")
fi

# Wait for the actual namespace, not merely for an open TCP listener.
"$PYTHON" - <<'PY'
import asyncio
from temporalio.api.workflowservice.v1 import DescribeNamespaceRequest, UpdateNamespaceRequest
from temporalio.api.namespace.v1 import NamespaceConfig
from google.protobuf.duration_pb2 import Duration
from temporalio.service import RPCError, RPCStatusCode
from real_debrid_vault.temporal.client import TemporalSettings, connect
async def ready():
    async with asyncio.timeout(30):
        settings = TemporalSettings()
        while True:
            try:
                client = await connect(settings)
                await client.workflow_service.describe_namespace(DescribeNamespaceRequest(namespace=settings.namespace))
                await client.workflow_service.update_namespace(UpdateNamespaceRequest(
                    namespace=settings.namespace, config=NamespaceConfig(
                        workflow_execution_retention_ttl=Duration(seconds=30 * 86400))))
                return
            except RPCError as exc:
                if exc.status not in {RPCStatusCode.UNAVAILABLE, RPCStatusCode.NOT_FOUND}:
                    raise
                await asyncio.sleep(0.2)
            except (RuntimeError, OSError):
                await asyncio.sleep(0.2)
asyncio.run(ready())
PY

"$PYTHON" -m real_debrid_vault.temporal.worker &
WORKER_PID=$!
OWNED_PIDS+=("$WORKER_PID")
"$PYTHON" -m uvicorn real_debrid_vault.main:app --host 127.0.0.1 --port "$VAULT_API_PORT" --no-access-log --no-proxy-headers &
OWNED_PIDS+=("$!")
(
  cd "$ROOT/apps/web"
  export VAULT_BACKEND_URL="http://127.0.0.1:$VAULT_API_PORT"
  exec ./node_modules/.bin/next dev --hostname 127.0.0.1 --port "$VAULT_FRONTEND_PORT"
) &
OWNED_PIDS+=("$!")

# Announce readiness only once the HTTP services and this Worker's pollers are ready.
"$PYTHON" - "$VAULT_API_PORT" "$VAULT_FRONTEND_PORT" "$WORKER_PID" "${OWNED_PIDS[@]}" <<'PY'
import asyncio, os, sys
import httpx
from temporalio.api.workflowservice.v1 import DescribeTaskQueueRequest
from temporalio.api.taskqueue.v1 import TaskQueue
from temporalio.api.enums.v1 import TaskQueueType
from real_debrid_vault.temporal.client import TemporalSettings, connect

async def ready():
    settings = TemporalSettings()
    identity = f"vault-worker/{sys.argv[3]}"
    async with asyncio.timeout(45), httpx.AsyncClient(timeout=2, trust_env=False) as http:
        client = await connect(settings)
        while True:
            for pid in map(int, sys.argv[4:]):
                try:
                    os.kill(pid, 0)
                except ProcessLookupError:
                    raise SystemExit(f"Vault service {pid} exited during startup. See the log.") from None
            try:
                api = await http.get(f"http://127.0.0.1:{sys.argv[1]}/ready")
                frontend = await http.get(f"http://127.0.0.1:{sys.argv[2]}")
                if api.status_code == frontend.status_code == 200:
                    queues = [await client.workflow_service.describe_task_queue(
                        DescribeTaskQueueRequest(namespace=settings.namespace,
                            task_queue=TaskQueue(name=settings.task_queue), task_queue_type=kind)
                    ) for kind in (TaskQueueType.TASK_QUEUE_TYPE_WORKFLOW, TaskQueueType.TASK_QUEUE_TYPE_ACTIVITY)]
                    if all(any(p.identity == identity for p in queue.pollers) for queue in queues):
                        return
            except httpx.RequestError:
                pass
            await asyncio.sleep(0.2)

try:
    asyncio.run(ready())
except TimeoutError:
    raise SystemExit("Vault startup did not become ready within 45 seconds. See the log.") from None
PY
printf 'Vault: http://localhost:%s | Temporal: http://127.0.0.1:%s\n' "$VAULT_FRONTEND_PORT" "$VAULT_TEMPORAL_UI_PORT"
while true; do
  for pid in "${OWNED_PIDS[@]}"; do
    if ! kill -0 "$pid" 2>/dev/null; then
      if wait "$pid"; then code=1; else code=$?; fi
      printf 'Vault service %s exited (%s). See the startup log.\n' "$pid" "$code" >&2
      exit "$code"
    fi
  done
  sleep 1
done
