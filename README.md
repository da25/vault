# Real Debrid Vault

A local media library with horizontal artwork, card previews, YouTube trailers, and Real-Debrid
playback. PostgreSQL stores source entries and accepted TMDB identities. Temporal runs
synchronization; PydanticAI identifies entries using validated TMDB tools.

## Requirements

- Python 3.12+, uv, Node.js 22+, PostgreSQL 18 and the Temporal CLI.
- Docker Compose can provide the local PostgreSQL instance.
- Your own Real-Debrid account, TMDB API key, and configured Ollama model/backend.
- IINA is optional on macOS. Set `IINA_ENABLED=false` for playlist downloads instead,
  including when running on another operating system.

## Install and configure

```sh
uv sync --locked --all-packages
npm --prefix frontend ci
test -e backend/.env || cp backend/.env.example backend/.env
chmod 600 backend/.env
```

Edit `backend/.env` before starting:

- Set `TMDB_API_KEY`, `OLLAMA_MODEL` and `OLLAMA_URL` for your own services.
- Set `OLLAMA_API_KEY` if your chosen backend requires authentication.
- Optionally set `FANART_API_KEY` for horizontal artwork.
- Connect Real-Debrid through the UI. `RD_API_TOKEN` is an optional alternative using your own token.
- The example template contains no personal credentials. Never commit the populated `.env` file.

## Run

```sh
docker compose up -d --wait postgres
./start.sh
```

Open [Vault](http://localhost:3000) and connect your account, then choose **Sync library**.
The launcher applies migrations and starts the API, frontend, Worker and local Temporal service.
[Temporal UI](http://127.0.0.1:8233) shows Workflow execution and failures.
The listeners are local-only; this is not an authenticated hosted service.

The default Compose database credentials are public local-development defaults. Configure
`DATABASE_URL` and Compose settings when using a different database. Local databases and
Temporal history can contain private information and must not be committed.

## Checks

```sh
.venv/bin/ruff check .
.venv/bin/ruff format --check .
.venv/bin/ty check
.venv/bin/python -m unittest discover -s backend/tests -v
npm --prefix frontend test
npm --prefix frontend run typecheck
npm --prefix frontend run lint
npm --prefix frontend run check:api-drift
npm --prefix frontend run build
```

Backend integration tests use isolated PostgreSQL schemas and Temporal services with synthetic
providers. No test needs your API credentials. Model output validation establishes structure
and evidence provenance, not identification accuracy; evaluate your chosen model before
trusting automatic associations. TV playback and multi-film collections are not supported.

The current lint toolchain has a known moderate transitive advisory and a maintenance limitation;
no forced dependency overrides or audit suppressions are applied.

TMDB supplies film metadata. This product uses the TMDB API and is not endorsed or certified by TMDB.
