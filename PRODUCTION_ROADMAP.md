# Real Debrid Vault — Production Roadmap

> Written from the perspective of a senior staff engineer evaluating this codebase for a transition from single-user local tool to a multi-user hosted platform.

---

## 1. Configuration Audit

### Currently hardcoded / in config

| Value | Location | Current value | Per-env? | Per-user? | Production risk |
|-------|----------|---------------|----------|-----------|-----------------|
| `stream_base_url` | `config.py` | `http://localhost:8765` | **Yes** | **Yes** | **Critical** — baked into `real_debrid_entry.stream_url` at sync time; every row in the DB has `localhost:8765` embedded. Wrong for any deployed instance. |
| `database_url` | `config.py` | `sqlite:///…/real_debrid_vault.db` | **Yes** | No (single DB, partitioned by user) | SQLite is unacceptable for multi-user; must switch to PostgreSQL |
| `rclone_remote` | `config.py` | `"realdebrid:"` | No | **Yes** | Per-user rclone config doesn't scale; must be replaced with direct API token |
| `iina_cli` | `config.py` | `/Applications/IINA.app/…` | **Yes** | **Yes** | macOS-only hardcoded path; any non-mac deployment breaks silently |
| `server_port` | `config.py` | `8766` | **Yes** | No | Fine for dev; in production use `0.0.0.0:80` behind a reverse proxy |
| `ollama_url` | `config.py` | `http://localhost:11434` | **Yes** | No | Requires local Ollama; irrelevant if always using cloud model |
| `ollama_model` | `config.py` | `"gemma4:31b"` | **Yes** | No | Should differ: small fast model in dev, best model in prod |
| `tmdb_poster_base` | `config.py` | `https://image.tmdb.org/t/p/w500` | No | No | Fine as-is; only change if you add poster size options |
| `TMDB_API_KEY` | `.env` | plaintext | **Yes** | Shared across users | In production: GCP Secret Manager / AWS Secrets Manager, never .env |
| `OLLAMA_API_KEY` | `.env` | plaintext | **Yes** | Shared across users | Same as above |
| CORS origins | `main.py:116` | `["http://localhost:3000", "http://localhost:8766"]` | **Yes** | No | **Critical** — will reject all production frontend requests |
| Backend URL | `frontend/next.config.ts:8,12` | `http://localhost:8766` | **Yes** | No | Hardcoded in Next.js rewrites; fine for dev, breaks in production |
| Log directory | `logging_config.py:23` | `~/.logs` | **Yes** | No | `~` is undefined in a container; must be configurable |
| Playlist file path | `api/playlist.py:16` | derived from DB path | No | **Yes** | Per-user in multi-user; or generate signed URLs instead of local files |
| `playlist.m3u8` self-URL | `api/playlist.py:35` | `http://localhost:{PORT}/playlist.m3u8` | **Yes** | No | **Critical** — the URL baked into M3U8 must be the public hostname |
| Alembic `script_location` | `backend/alembic.ini` | `%(here)s/migrations` | No | No | Fine |
| `connect_args check_same_thread` | `database.py:15` | `False` | No | No | SQLite-only; remove when switching to PostgreSQL |

### What needs to move into config immediately (pre-production)

```python
class Settings(BaseSettings):
    # Add:
    environment:        str   = "development"    # development | staging | production
    cors_origins:       list[str] = ["http://localhost:3000"]
    public_base_url:    str   = "http://localhost:8766"  # used in M3U8 URLs, playlist links
    log_dir:            Path  = Path.home() / ".logs"
    real_debrid_api_key: str  = ""               # per-user in future; shared for now
    playback_mode:      str   = "iina"           # iina | vlc | web | redirect
```

---

## 2. Multi-User Architecture

### 2a. Real-Debrid Connection Model

**Today:** rclone WebDAV remote named `"realdebrid:"` in `~/.config/rclone/rclone.conf`. Works perfectly for a single local user. Completely unsuitable for a hosted service.

**The rclone problem:** rclone is a CLI tool installed locally. In a multi-user server context, you cannot have one rclone config per user on a shared server. rclone was a convenience abstraction — the right move for production is to talk to Real-Debrid's REST API directly.

**Real-Debrid API capabilities (direct replacement for rclone):**

| What rclone does | Real-Debrid API equivalent |
|-----------------|---------------------------|
| `rclone lsjson --recursive realdebrid:` | `GET /rest/1.0/torrents` (paginated) + `GET /rest/1.0/torrents/info/{id}` per torrent |
| `rclone serve http` (stream server) | Direct CDN URLs from `GET /rest/1.0/torrents/info/{id}` → `links[]` → `POST /rest/1.0/unrestrict/link` |
| WebDAV auth | `Authorization: Bearer {api_token}` on every request |

**What we lose by dropping rclone:**
- rclone's VFS caching (seek-and-buffer logic is excellent for video). The Real-Debrid CDN supports range requests natively, but seeking in IINA/VLC would rely on the CDN's response time directly.
- The rclone HTTP server's `Accept-Ranges: bytes` implementation. Direct CDN URLs also support range requests but vary by provider.

**What we gain:**
- No rclone installation required on the server
- Per-user API tokens stored in the DB, not in rclone.conf
- Proper pagination (rclone lsjson loads everything into RAM)
- Can parallelize torrent info fetching (`asyncio.gather` over all torrent IDs)

**User onboarding flow:**
```
User opens app → "Connect Real-Debrid" screen
→ pastes their API token (from real-debrid.com/apitoken)
→ backend validates: GET /rest/1.0/user with that token
→ token stored encrypted in users table
→ background sync begins
```

No OAuth needed — Real-Debrid exposes a plain API token. Simpler and more reliable.

### 2b. Database Schema Changes for Multi-User

Every table that is currently implicitly scoped to "the one user" needs a `user_id` foreign key:

```sql
-- New table
CREATE TABLE users (
    id          SERIAL PRIMARY KEY,
    email       TEXT UNIQUE NOT NULL,
    rd_api_key  TEXT NOT NULL,              -- encrypted at rest
    created_at  TIMESTAMPTZ DEFAULT now(),
    updated_at  TIMESTAMPTZ DEFAULT now()
);

-- Add user_id FK to these tables:
ALTER TABLE real_debrid_entry ADD COLUMN user_id INT REFERENCES users(id) ON DELETE CASCADE;
ALTER TABLE movie              ADD COLUMN user_id INT REFERENCES users(id) ON DELETE CASCADE;
ALTER TABLE movie_version      ADD COLUMN user_id INT REFERENCES users(id) ON DELETE CASCADE;
ALTER TABLE movie_metadata     ADD COLUMN user_id INT REFERENCES users(id) ON DELETE CASCADE;
ALTER TABLE sync_run           ADD COLUMN user_id INT REFERENCES users(id) ON DELETE CASCADE;
```

**Unique constraints must become user-scoped:**
- `real_debrid_entry.file_path`: `UNIQUE(user_id, file_path)` — same file path is fine for two different users
- `real_debrid_entry.stream_url`: `UNIQUE(user_id, stream_url)` — same logic
- `movie_version.entry_id`: `UNIQUE(entry_id)` — this can stay global since entries are already user-scoped

**New indexes needed:**
- `CREATE INDEX ON real_debrid_entry(user_id, is_deleted)` — every query filters on both
- `CREATE INDEX ON movie(user_id, is_active)` — same
- `CREATE INDEX ON sync_run(user_id, started_at DESC)` — for listing history per user

**PostgreSQL migration path:**
1. Swap `database_url` to PostgreSQL DSN (pydantic-settings picks it up from env)
2. Drop `connect_args={"check_same_thread": False}` (SQLite-only)
3. Drop the `@event.listens_for` PRAGMA listener (SQLite-only)
4. Add `sqlalchemy.pool_pre_ping = True` for connection health
5. Run `alembic upgrade head` — migrations work identically

### 2c. Authentication

For a web-hosted version, JWT is the right choice:
- `POST /api/auth/register` → create user + return JWT
- `POST /api/auth/login` → validate credentials + return JWT
- `GET /api/auth/me` → validate JWT + return user profile
- All other endpoints: `Depends(get_current_user)` FastAPI dependency

The `get_current_user` dependency injects `user_id` into every request, which then scopes all DB queries to that user's data.

For the single-user local deployment, authentication can be disabled entirely via `AUTH_ENABLED=false` in config — which is the current state.

### 2d. File Streaming in Multi-User Context

The current flow: `stream_url = "http://localhost:8765/{file_path}"` — baked into the DB at sync time.

This breaks in three ways for multi-user:
1. `localhost:8765` refers to the rclone server running on the user's machine, not the server
2. Different users have different Real-Debrid files; a shared URL namespace won't work
3. The URL is stored permanently in the DB — if the streaming mechanism changes, all rows are stale

**The fix: don't store the final stream URL in the DB.** Store the Real-Debrid `torrent_id` and `link` (the raw CDN link). Generate the streamable URL at request time:

```python
# Instead of:
stream_url = "http://localhost:8765/torrents/filename.mkv"  # stored in DB

# Store in DB:
rd_torrent_id = "ABC123"
rd_link       = "https://real-debrid.com/d/XXXXXX"  # the download link from their API

# Generate at request time via POST /api/unrestrict/link:
unrestricted = await rd_client.unrestrict_link(rd_link, user_token)
stream_url   = unrestricted["download"]  # actual CDN URL, short-lived
```

Real-Debrid's unrestricted links are short-lived (hours). This is fine for streaming — generate on demand, don't cache.

For the local single-user case: keep rclone as an option. The `PlaybackMode` config determines the strategy:
- `rclone_local` → use rclone HTTP server on localhost (current behavior, for local use)
- `rd_api` → unrestrict on demand via Real-Debrid API (for hosted use)

### 2e. Deployment

**Local (current):** `start.sh` on the user's machine. Fine.

**Hosted (future):**
- Backend: Docker container → Cloud Run (Google) or Fly.io. Stateless; DB is external PostgreSQL.
- Frontend: Vercel (zero-config for Next.js).
- Background jobs (sync, enrich): Cloud Run Jobs or Cloud Tasks for per-user sync triggers.
- No rclone on the server — Real-Debrid API directly.

**Docker considerations for backend:**
- `FROM python:3.12-slim` + `uv` for dependency installation
- Mount nothing — all state in external PostgreSQL
- Environment variables via Cloud Run secrets / Fly secrets
- Health endpoint: `GET /api/health` (not yet implemented)

---

## 3. Environment Strategy

### Recommended structure (pydantic-settings is sufficient; dynaconf adds complexity without benefit here)

```
backend/
  .env                    # local dev only, gitignored
  .env.example            # committed, documents all keys
  src/real_debrid_vault/
    config.py             # Settings class reads from env vars
```

**Environment profiles via `APP_ENV` variable:**

```python
class Settings(BaseSettings):
    app_env: str = "development"  # development | staging | production

    @property
    def is_production(self) -> bool:
        return self.app_env == "production"

    @property
    def log_level(self) -> str:
        return "WARNING" if self.is_production else "DEBUG"

    @property
    def reload(self) -> bool:
        return self.app_env == "development"
```

**Per-environment values:**

| Setting | development | staging | production |
|---------|-------------|---------|------------|
| `database_url` | `sqlite:///…` | `postgresql://…` | `postgresql://…` |
| `cors_origins` | `["localhost:3000"]` | `["staging.rdvault.com"]` | `["rdvault.com"]` |
| `ollama_model` | `qwen2.5:3b` (local, fast) | `gemma4:31b` (cloud) | `gemma4:31b` |
| `log_dir` | `~/.logs` | `/var/log/rdvault` | stdout (JSON, aggregated by Cloud Logging) |
| `reload` | True | False | False |
| `auth_enabled` | False | True | True |

**dynaconf vs pydantic-settings:** For this project, pydantic-settings is the right choice. dynaconf adds value when you have many environments with overlapping TOML files and want layered config. For a team of 1-5 developers with clear env separation, pydantic-settings + environment variables is simpler and already in use.

---

## 4. Real-Debrid Connection Evolution

### Phase 1 (now): rclone WebDAV

What we have. Works. Single user, local machine.

```
rclone lsjson realdebrid: → file listing
rclone serve http realdebrid: → stream server on :8765
```

**Limitations:** rclone process must be running. Not deployable. No per-user isolation.

### Phase 2 (next): Real-Debrid API + rclone optional

Replace `scanner/refresh.py`'s rclone subprocess calls with direct Real-Debrid API:

```python
class RealDebridClient:
    BASE = "https://api.real-debrid.com/rest/1.0"

    async def list_torrents(self, token: str) -> list[dict]:
        """Paginated: GET /torrents?limit=100&page=N"""

    async def torrent_info(self, token: str, torrent_id: str) -> dict:
        """GET /torrents/info/{id} → {files: [{id, path, bytes, selected}]}"""

    async def unrestrict_link(self, token: str, link: str) -> str:
        """POST /unrestrict/link → download URL (short-lived CDN)"""
```

The scan becomes: `list_torrents()` → for each torrent, `torrent_info()` to get files → build `RealDebridEntry` rows with `rd_torrent_id` and `rd_link` instead of `file_path` and `stream_url`.

**Parallelism:** torrent_info can be called in parallel — Real-Debrid allows ~10 req/s. `asyncio.gather` with `Semaphore(8)`.

### Phase 3 (production): Per-user API tokens, no rclone at all

Each `User` row has `rd_api_key` (encrypted). All scanner operations take `(session, user_id)` instead of relying on a global rclone remote. The background sync job is per-user.

---

## 5. Playback Architecture Evolution

### Current: iina:// URL scheme

```
POST /api/play → write playlist.m3u8 to disk → iina-cli opens it
```

Constraints: macOS only. IINA must be installed. rclone server must be running. The M3U8 URL is `http://localhost:PORT/playlist.m3u8` — wrong for any hosted scenario.

### Path to web player

The stream URL is already an HTTP URL. The only blocker for a web player is CORS — Real-Debrid's CDN likely doesn't allow cross-origin requests from a browser.

**Option A: Backend redirect (simplest)**
```
GET /api/stream/{entry_id}
→ generate unrestricted CDN URL via Real-Debrid API
→ return 302 redirect to CDN URL
→ browser fetches video from CDN directly
```
The browser follows the redirect. Works if the CDN allows cross-origin range requests. Test first.

**Option B: Backend proxy (safe, more bandwidth)**
```
GET /api/stream/{entry_id}
→ generate CDN URL
→ backend streams bytes from CDN → client
```
Backend is in the data path. Higher cost (bandwidth), but guarantees CORS and allows range request handling. Use nginx or a streaming proxy library, not the Python app server.

**Option C: Signed URL with a CORS proxy**
Generate a signed URL server-side, return it to the frontend, let the browser make range requests. Add a lightweight CORS proxy for the CDN if needed.

### Playback mode enum

```python
class PlaybackMode(str, Enum):
    IINA       = "iina"       # macOS, local rclone server, current
    VLC        = "vlc"        # any OS, local rclone server
    WEB        = "web"        # browser, requires stream endpoint
    REDIRECT   = "redirect"   # return URL to client, client decides player
    DLNA       = "dlna"       # existing serve_realdebrid function
```

The `POST /api/play` endpoint behavior switches on `settings.playback_mode`. The frontend plays video in-page when mode is `web`, calls `iina://` when mode is `iina`.

---

## 6. Production Concerns

### 6a. Secret management

**Current:** API keys in `.env` file (plaintext). Acceptable for local dev. Unacceptable for production.

**Production path:**
- GCP: Secret Manager. Cloud Run reads secrets as env vars at container startup. No .env files on the server.
- Self-hosted: HashiCorp Vault or Doppler.
- The `Settings` class requires no changes — pydantic-settings reads from env vars regardless of source.

Keys to protect:
- `TMDB_API_KEY` — shared across all users; one key, rotate if abused
- `OLLAMA_API_KEY` — same
- `rd_api_key` per user — **encrypt at rest in the database** (`user.rd_api_key` should be encrypted, not plaintext)

### 6b. Log aggregation

**Current:** `~/.logs/rdv-backend_TIMESTAMP.log` — per-process JSON files.

`logging_config.py:23` hardcodes `LOG_DIR = Path.home() / ".logs"`. In a container, `~` may not be writable or persistent.

**Production path:**
- `log_dir` moves into `Settings` (configurable)
- In production (`APP_ENV=production`): log to stdout only (JSON format). The container runtime (Cloud Run, Fly.io, Kubernetes) ships stdout to Cloud Logging / Datadog / Loki.
- No file handler in production: `if settings.is_production: skip_file_handler = True`
- Add a `request_id` header (`X-Request-ID`) to every response for distributed tracing — already partially done in `RequestLoggingMiddleware`.

### 6c. The `stream_url` baked into the DB

**This is the most dangerous technical debt for production.**

`scanner/refresh.py` constructs `stream_url = f"{settings.stream_base_url}/{v['Path']}"` and stores it in `real_debrid_entry.stream_url`. Every row in the DB now has `http://localhost:8765/...` baked in.

If `stream_base_url` changes (new machine, new port, hosted deployment), all existing rows are wrong. Resolving this requires a mass UPDATE or a full re-sync.

**The fix:** store `file_path` (the rclone-relative path, e.g. `torrents/Film/file.mkv`) in `real_debrid_entry` and compute `stream_url` at query time:

```python
# In api/movies.py:
stream_url = f"{settings.stream_base_url}/{entry.file_path}"
```

Or in the Phase 2 API model: store `rd_torrent_id` + `rd_link` and unrestrict at play time. Either way, don't bake the base URL into stored data.

### 6d. Rate limiting

No rate limiting on any API endpoint. In production:
- `POST /api/sync` — expensive (rclone scan + DB transaction). Should be rate-limited to once per 5 minutes per user.
- `GET /api/movies` — cheap. No rate limit needed.
- `POST /api/play` — cheap. No rate limit needed.
- `GET /api/tmdb/{id}` — calls external TMDB API if not cached. Rate limit to 10/minute per user.

Use `slowapi` (FastAPI-compatible rate limiter backed by Redis or in-memory) for this.

### 6e. TMDB API key

Currently one shared key for the whole app (`Settings.tmdb_api_key`). TMDB's free tier allows 40 req/10s. For 1000 users all syncing simultaneously, this would be exhausted immediately.

**Options:**
1. **Shared key + request queue:** queue TMDB calls behind a global rate limiter; enrichment is async so latency is acceptable
2. **Per-user key:** ask users to provide their own TMDB key during onboarding (TMDB accounts are free)
3. **TMDB API v4 (Read Access Token):** higher rate limits, still shared

Option 1 is simplest for MVP. Option 2 scales better but adds onboarding friction.

### 6f. Ollama / LLM for title extraction

Currently: cloud Ollama (`gemma4:31b`) or local (`qwen2.5:3b`).

For 1000 users syncing simultaneously, the LLM bottleneck becomes real. Title extraction runs per-new-entry, and gemma4:31b has non-trivial latency.

**Options:**
1. **Cache aggressively:** most torrent names are shared (many people have the same release). A `title_extraction_cache` table keyed by `folder_name` would eliminate LLM calls for already-seen folder names.
2. **Async queue:** put LLM extraction in a task queue (Celery + Redis, or Cloud Tasks). Enrichment happens in background; movies appear without titles first, then fill in.
3. **Regex fallback for confident cases:** the LLM is only needed for ambiguous names. `"Decision.to.Leave.2022.UHD.BluRay.mkv"` is unambiguous — the year + well-known title means regex + TMDB year search works fine. Only use LLM for the ~20% of filenames that are genuinely garbled.

### 6g. Health and readiness endpoints

Currently missing. Needed for:
- Load balancer health checks
- Container readiness probes
- Uptime monitoring

Add:
```python
@app.get("/api/health")
def health() -> dict:
    return {"status": "ok", "version": "1.0.0"}

@app.get("/api/ready")
def ready(session: DbSession) -> dict:
    # Check DB connectivity
    session.exec(select(func.count(Movie.id))).one()
    return {"status": "ready"}
```

### 6h. Migration strategy: single-user → multi-user

1. Add `users` table via Alembic
2. Create a "migration user" representing the current installation's data
3. Backfill `user_id` on all existing rows with that user's ID
4. Add UNIQUE constraints as `(user_id, field)` instead of just `(field)` for `file_path`, `stream_url`
5. Switch to PostgreSQL (swap `database_url`, run `alembic upgrade head`)
6. Add auth middleware with `AUTH_ENABLED` toggle (False for existing single-user installs)
7. Ship — existing users see no change; new multi-user deployments enable auth

---

## Summary: Priority order for production work

| Priority | Item | Effort | Impact |
|----------|------|--------|--------|
| P0 | Fix `stream_url` baked into DB | Low | Unblocks all hosted deployments |
| P0 | Move `cors_origins` + `public_base_url` into config | Low | Required for any non-localhost deployment |
| P0 | Make `log_dir` configurable; stdout-only in production | Low | Required for containers |
| P1 | Add `/api/health` and `/api/ready` | Low | Required for load balancers |
| P1 | Secret management (Secret Manager instead of .env) | Medium | Security requirement |
| P1 | Replace rclone subprocess with Real-Debrid API client | High | Enables hosted multi-user |
| P2 | Add `users` table + `user_id` FK on all tables | High | Multi-user prerequisite |
| P2 | JWT authentication layer | Medium | Multi-user prerequisite |
| P2 | Switch to PostgreSQL | Medium | Multi-user prerequisite |
| P3 | Title extraction cache by `folder_name` | Low | Reduces LLM cost at scale |
| P3 | Web player (redirect or proxy stream endpoint) | Medium | Cross-platform playback |
| P3 | Rate limiting on sync/enrich endpoints | Low | Required at scale |
