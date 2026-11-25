# Real Debrid Vault

A local media library with horizontal artwork, card-anchored YouTube trailers and
Real-Debrid playback. FastAPI, Next.js, PostgreSQL 18, Temporal and PydanticAI.
Currently supports movies; TV playback, collections and multi-user hosting are deferred.

## Layout

- `apps/media-library/`: independent Kotlin/Spring Boot backend; see its [setup guide](apps/media-library/README.md).
- `apps/backend-python/`: Python API, Temporal Worker, migrations and tests.
- `apps/web/`: shared Next.js UI.
- Root: development launcher, Compose, Python workspace and CI.

## Setup

Requires Python 3.12+, uv, Node.js 22+, Docker Compose and the Temporal CLI. The launcher
requires Bash and Unix-style tooling. IINA is optional on macOS; set `IINA_ENABLED=false`
for playlist downloads instead. Other operating systems have not been verified.

```sh
uv sync --locked --all-packages
npm --prefix apps/web ci
test -e apps/backend-python/.env || cp apps/backend-python/.env.example apps/backend-python/.env
chmod 600 apps/backend-python/.env
```

Edit `apps/backend-python/.env`:

- Set your own `TMDB_API_KEY`, `OLLAMA_MODEL` and `OLLAMA_URL`.
- Local Ollama defaults to `http://127.0.0.1:11434`. For Ollama Cloud, use
  `https://ollama.com` and your `OLLAMA_API_KEY`. Entry names and tool results are sent
  to the configured model service.
- `FANART_API_KEY` optionally supplies horizontal artwork.
- Connect Real-Debrid through the UI; `RD_API_TOKEN` is an optional alternative.

```sh
docker compose --env-file apps/backend-python/.env up -d --wait postgres
./start.sh
```

Open [Vault](http://localhost:3000), connect your account and choose **Sync library**.
[Temporal UI](http://127.0.0.1:8233) shows execution history and failures.
The launcher applies migrations and starts the API, frontend, Worker and a persistent local
Temporal development service. All listeners bind to loopback; this is not an authenticated
hosted service. Migration `0005` discards legacy development library/job data while preserving
account credentials. Stop old Workers before migrating.

## Configuration

Set values in `apps/backend-python/.env` or export them; exported values take precedence.

| Setting | Default |
|---|---|
| `SERVER_PORT` | `8766` |
| `FRONTEND_PORT` | `3000` |
| `TEMPORAL_ADDRESS` | `127.0.0.1:7233` |
| `TEMPORAL_UI_PORT` | `8233` |
| `TEMPORAL_NAMESPACE` / `TEMPORAL_TASK_QUEUE` | `vault` / `vault-sync` |
| `VAULT_POSTGRES_PORT` / `VAULT_POSTGRES_CONTAINER_PORT` | `55432` / `5432` |
| `OLLAMA_URL` | `http://127.0.0.1:11434` |

- API/frontend ports also configure the proxy, readiness checks and default browser/playback
  origins. Explicit `DATABASE_URL`, `BROWSER_ORIGINS` and `PUBLIC_BASE_URL` override defaults.
- API, frontend, Temporal RPC and UI ports must differ. Changing settings does not reconfigure
  an already-running Temporal service. Standalone Next.js uses `--port`/`PORT` and
  `SERVER_PORT` or `VAULT_BACKEND_URL` for its proxy target.
- Database user/database `vault` and password `vault-local` are public development defaults.
  Changing Compose's `VAULT_POSTGRES_PASSWORD` also requires a matching `DATABASE_URL`;
  it does not change an existing database role's password.
- `RD_PUBLIC_CLIENT_ID` defaults to `X245A4XAIBGVM`, the public shared application identifier
  in [Real-Debrid's documentation](https://api.real-debrid.com/#section/Authentication), not
  an account token. Account-bound credentials must remain private.
- Optional `TEMPORAL_EXECUTION_CONFIG` points to a secret-free policy JSON; use the same policy
  for API and Worker. Other settings live in `apps/backend-python/src/real_debrid_vault/config.py` and
  `apps/backend-python/src/real_debrid_vault/temporal/client.py`.

## Operation and limits

- Each selected account scans in bounded pages. Every source entry must be `downloaded`.
  Only a complete successful scan deletes missing entries. Accepted media associations are
  retained; unresolved entries are reconsidered on a later requested sync.
- Temporal owns retries, cancellation and continuation. Cancel through the UI. After forced
  termination, revoke stale writes with
  `.venv/bin/python -m real_debrid_vault.temporal.worker --recover-terminal TEMPORAL_RUN_ID`.
  Recovery verifies the terminal execution chain; it cannot revoke a running execution.
- `/health` checks liveness, `/ready` checks API/database readiness, and `/health/dependencies`
  reports PostgreSQL, Temporal and Worker availability. HTTP errors use RFC 9457 Problem Details.
- Model output validation does not prove identification accuracy. Evaluate your model before
  trusting associations, especially for different works sharing a title.
- Preview sizes come from fresh Real-Debrid file details. Torrent totals are not necessarily
  individual video sizes. No ffprobe installation is required.
- Browser policies may prevent audible autoplay. Trailer behavior and desktop-player handoff
  require interactive verification; passing tests/builds do not establish those behaviors.
- Device-login attempts and playback grants are API-process state. Grants expire after
  15 minutes or an API restart. Durable multi-user hosting requires further work.
- The lint toolchain has a known moderate transitive minimatch advisory and an ESLint 9
  maintenance gap. No forced cross-major override or audit suppression is applied.

Logs go to the terminal. If your shell provides `run-logged`, read its full `--help` first:

```sh
run-logged --label vault-local ./start.sh
tail -f ~/.logs/vault-local_ts-latest.log
```

`LOG_FORMAT=json` selects JSON; `SQL_LOGGING=true` adds SQL timings with hidden bound values.
Logs redact credentials/private links but still contain account names, source names and paths.
Keep logs, `.env`, databases, Temporal history, IDE state and playground files private. Share a
reviewed Git checkout, not the complete working folder. Git history retains commit authorship.

## Checks

PostgreSQL 18 is required. Tests use disposable schemas and isolated Temporal services with
synthetic upstreams; `VAULT_TEST_DATABASE_URL` can select a separate test database.

```sh
.venv/bin/ruff check .
.venv/bin/ruff format --check .
.venv/bin/ty check
bash -n start.sh
.venv/bin/python -m unittest discover -s apps/backend-python/tests -v
npm --prefix apps/web run check:api-drift
npm --prefix apps/web run typecheck
npm --prefix apps/web run lint
npm --prefix apps/web test
npm --prefix apps/web run build
```

Regenerate API types with `npm --prefix apps/web run generate:api`; no running API is needed.

## Optional agent skills

Install only as needed, scoped to this project. Bundles and registrations are Git-ignored.

- [temporal-developer](https://github.com/temporalio/skill-temporal-developer)
- [frontend-design](https://github.com/anthropics/skills/tree/main/skills/frontend-design)
- [apple-design-principles](https://github.com/gowthamoleti/principlesofgreatdesign) — community skill
- [tanstack-query](https://github.com/tanstack-skills/tanstack-skills) — community skill

This product uses the TMDB API and is not endorsed or certified by TMDB.
