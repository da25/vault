# AGENTS — real_debrid_vault

A Real-Debrid library browser. Scans your Real-Debrid account via the REST API, enriches with TMDB metadata, and lets you browse trailers and play films in IINA via a Next.js UI backed by a FastAPI API.

---

## Project structure

```
real_debrid_vault/
├── backend/                    # Python package (uv project)
│   ├── pyproject.toml          # deps: fastapi, sqlmodel, alembic, httpx, litellm, structlog
│   ├── alembic.ini
│   ├── .env                    # TMDB_API_KEY, OLLAMA_API_KEY, FANART_API_KEY (gitignored)
│   ├── real_debrid_vault.db    # SQLite (gitignored)
│   ├── migrations/
│   └── src/real_debrid_vault/
│       ├── main.py             # FastAPI app entrypoint
│       ├── config.py           # pydantic-settings config
│       ├── database.py         # SQLAlchemy engine + pragmas + session dep
│       ├── models.py           # SQLModel table definitions
│       ├── logging_config.py   # structlog setup (console + file JSON)
│       ├── deps.py             # FastAPI dependency aliases
│       ├── api/
│       │   ├── auth.py         # POST /api/auth/rd (device flow), DELETE, GET /me, GET /refresh
│       │   ├── movies.py       # GET /api/movies, GET /api/movies/versions/{movie_id}
│       │   ├── playlist.py     # POST /api/play, GET /playlist.m3u8
│       │   ├── stream.py       # GET /api/stream/{entry_id} → 307 redirect to CDN
│       │   ├── sync.py         # POST /api/sync, GET /api/sync/status, GET /api/sync/history
│       │   └── tmdb.py         # GET /api/tmdb/{tmdb_id}
│       ├── middleware/
│       │   └── request_logging.py
│       └── scanner/
│           ├── rd_api.py           # GET /torrents (paginated) → list[RDTorrent]
│           ├── title_extractor.py  # LLM: folder_name → {parsed_title, year, quality, codec, ...}
│           └── refresh.py          # SCAN → PARSE → ENRICH pipeline
├── frontend/                   # Next.js 16 App Router (TypeScript, Tailwind, shadcn/ui)
│   └── src/
│       ├── app/
│       │   ├── page.tsx        # Root: shows ConnectPage if not auth'd, else TrailerBrowser
│       │   └── layout.tsx      # Root layout
│       ├── components/
│       │   ├── TrailerBrowser.tsx  # 3-col grid, ESC close, haze effect
│       │   ├── TrailerCard.tsx     # Card + expanded trailer player (react-youtube)
│       │   ├── ConnectPage.tsx     # RD OAuth device flow UI
│       │   └── Header.tsx          # Sort, search
│       ├── lib/api.ts
│       └── types/movies.ts
├── AGENTS.md
├── PRODUCTION_ROADMAP.md
└── README.md
```

---

## Data model

| Table | Purpose |
|-------|---------|
| `real_debrid_entry` | One row per TORRENT FOLDER. Raw data from RD. Keyed on `rd_torrent_id` (UNIQUE). |
| `movie` | Canonical film entity — TMDB-enriched. `is_active`. |
| `movie_version` | Junction: `movie_id` ↔ `entry_id`. Each entry belongs to exactly one movie. |
| `sync_run` | History of every sync with structural + enrich status counters. |
| `rd_connection` | OAuth tokens from device flow. Never hard-delete. |

### Key column notes

- `real_debrid_entry.parsed_title` — LLM-extracted title from `folder_name`
- `real_debrid_entry.file_size` — approximate from listing; accurate size fetched at play time
- `movie.parsed_title` — title as parsed by LLM (before TMDB canonical lookup)
- `movie.enriched_at` — when TMDB enrichment last ran

### SQL constraints

- `real_debrid_entry`: `UNIQUE(rd_torrent_id)`
- `movie`: `UNIQUE(tmdb_id)`
- `movie_version`: `UNIQUE(entry_id)`, FK cascade on both sides
- SQLite pragmas: `PRAGMA foreign_keys=ON`, `PRAGMA journal_mode=WAL`

---

## Services and ports

| Port | Service |
|------|---------|
| 8766 | FastAPI backend |
| 3000 | Next.js frontend |

---

## Running the project

```sh
# Terminal 1 — backend
cd backend && uv run uvicorn real_debrid_vault.main:app --host 0.0.0.0 --port 8766 --reload --reload-dir src

# Terminal 2 — frontend
cd frontend && npm run dev
```

Open http://localhost:3000 — shows ConnectPage on first run, trailer grid after auth.

---

## Database

SQLite at `backend/real_debrid_vault.db`. Managed by Alembic.

```sh
cd backend
uv run alembic upgrade head
uv run alembic revision -m "describe_change"
uv run alembic current
```

---

## API endpoints

| Method | Path | Description |
|--------|------|-------------|
| POST | `/api/auth/rd` | Start device flow — returns user_code + device_code |
| GET | `/api/auth/rd/status?device_code=...` | Poll until connected; exchanges token on success |
| GET | `/api/auth/rd/me` | Current RD account info |
| DELETE | `/api/auth/rd` | Disconnect |
| GET | `/api/movies` | Active movies (joined with versions) |
| GET | `/api/movies/versions/{movie_id}` | Versions for a movie — calls RD for max file sizes |
| GET | `/api/stream/{entry_id}` | 307 → CDN (fetches torrent info + unrestricts at play time) |
| POST | `/api/play` | Write M3U8 + open in IINA |
| POST | `/api/sync` | Full sync: SCAN + PARSE + ENRICH |
| GET | `/api/sync/status` | Latest SyncRun |
| GET | `/api/sync/history` | Last 20 SyncRuns |
| GET | `/api/tmdb/{tmdb_id}` | TMDB detail for a movie |

---

## Environment

`backend/.env`:
```
TMDB_API_KEY=<key>         # https://www.themoviedb.org/settings/api
OLLAMA_API_KEY=<key>       # https://ollama.com/settings/keys (cloud models)
FANART_API_KEY=<key>       # https://fanart.tv (horizontal movie thumbnails)
```

---

## Scanner pipeline (`scanner/refresh.py`)

**Three phases — all triggered by `POST /api/sync`:**

### 1. SCAN
- `GET /torrents` (paginated, status=downloaded only) → `list[RDTorrent]`
- Each torrent = one `real_debrid_entry` row, keyed on `rd_torrent_id`
- **1 paginated API call total** (not N+1)

### 2. PARSE
- LLM (Ollama `gemma4:31b` via cloud, or `qwen2.5:3b` local): `folder_name` → `{parsed_title, parsed_year, is_movie, quality, codec, edition, confidence}`
- No regex fallback — assume LLM always available
- Parallel: `parse_folder_names_parallel()`

### 3. ENRICH
- TMDB: `parsed_title + parsed_year` → canonical `{tmdb_id, title, year, poster, backdrop, fanart_thumb, youtube_trailer_key, runtime, genres, director}`
- Creates/updates `movie` row; creates `movie_version` link

### Play time (on demand, not during sync)
- `GET /api/stream/{entry_id}` → `GET /torrents/info/{rd_torrent_id}` → `max(file.bytes)` among selected → `POST /unrestrict/link` → `307`

---

## Common agent tasks

**Trigger a sync:**
```sh
curl -X POST http://localhost:8766/api/sync
```

**Check sync status:**
```sh
curl -s http://localhost:8766/api/sync/status | jq .
```

**Start RD device flow auth:**
```sh
curl -X POST http://localhost:8766/api/auth/rd | jq .
# Open the direct_verification_url in browser, then poll:
curl -s "http://localhost:8766/api/auth/rd/status?device_code=<device_code>" | jq .
```

**Check last sync errors:**
```sh
cat ~/.logs/rdv-backend_ts-latest.log | grep '"level":"error"'
```

**Fix a wrong TMDB match:**
```sh
sqlite3 backend/real_debrid_vault.db \
  "UPDATE movie SET tmdb_id=..., title='...', poster='https://image.tmdb.org/t/p/w500/...' WHERE id=..."
```

---

## Key documents

- `PRODUCTION_ROADMAP.md` — production readiness audit: P0/P1/P2/P3 priorities. **Read before any major architectural work.**
