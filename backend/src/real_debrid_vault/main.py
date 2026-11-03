"""
Real Debrid Vault — FastAPI backend entry point.

Architecture:
  RealDebridEntry  raw rclone mirror, one row per video file
  MediaMetadata    enriched from TMDB, FK → RealDebridEntry
  SyncRun          history of every rclone sync

Two-step workflow:
  POST /api/sync     mirror Real-Debrid → RealDebridEntry  (fast, no HTTP)
  POST /api/extract  enrich new entries with TMDB metadata  (slow, calls TMDB)
"""
from contextlib import asynccontextmanager
from pathlib import Path

import uvicorn
from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from fastapi.staticfiles import StaticFiles

from real_debrid_vault.api.movies import router as movies_router
from real_debrid_vault.api.playlist import router as playlist_router
from real_debrid_vault.api.sync import router as sync_router
from real_debrid_vault.config import get_settings
from real_debrid_vault.database import init_db
from real_debrid_vault.logging_config import current_log_file, get_logger, setup_logging
from real_debrid_vault.middleware.request_logging import RequestLoggingMiddleware

settings = get_settings()
ROOT     = Path(settings.database_url.replace("sqlite:///", "")).parent

DESCRIPTION = """
## Real Debrid Vault API

A local API for browsing and playing your [Real-Debrid](https://real-debrid.com) cached library.

### How it works

1. **Sync** — mirrors your Real-Debrid account into a local SQLite database by scanning the rclone remote.
   No external HTTP calls; purely structural.
2. **Extract** — enriches new entries with cleaned titles and TMDB posters.
   Only runs for entries not yet enriched (idempotent).
3. **Browse** — the `/api/movies` endpoint returns the joined view, ready for the UI.
4. **Play** — `POST /api/play` writes an M3U8 playlist and opens it in IINA.

### Data model

| Table | Purpose |
|-------|---------|
| `real_debrid_entry` | Raw mirror of the rclone remote. One row per video file. No interpretation. |
| `media_metadata` | Extracted title + TMDB data. FK → `real_debrid_entry`. Created by `/api/sync/extract`. |
| `sync_run` | History of every sync operation with stats. |

### Ports

| Port | Service |
|------|---------|
| `8765` | rclone HTTP server — streams video files (started separately via `serve_realdebrid`) |
| `8766` | This API |
| `3000` | Next.js frontend |
"""

TAGS = [
    {
        "name": "movies",
        "description": "Browse the film library. Returns a **joined view** of `real_debrid_entry` + `media_metadata`. "
                       "By default only returns `is_primary=true` rows (one poster per TMDB movie).",
    },
    {
        "name": "sync",
        "description": "Two-step pipeline: **sync** mirrors Real-Debrid → DB (fast), "
                       "**extract** enriches new entries with TMDB metadata (slow, only for new rows).",
    },
    {
        "name": "playlist",
        "description": "Create an M3U8 playlist from selected movies and open it directly in IINA.",
    },
]


@asynccontextmanager
async def lifespan(app: FastAPI):
    log_file = setup_logging()
    logger = get_logger(__name__)
    init_db()
    logger.info(
        "startup",
        url=f"http://localhost:{settings.server_port}",
        docs=f"http://localhost:{settings.server_port}/api/docs",
        log_file=str(log_file),
        db=settings.database_url,
        rclone_remote=settings.rclone_remote,
        stream_base=settings.stream_base_url,
    )
    yield
    logger.info("shutdown")


app = FastAPI(
    title="Real Debrid Vault",
    version="1.0.0",
    description=DESCRIPTION,
    openapi_tags=TAGS,
    lifespan=lifespan,
    docs_url="/api/docs",
    openapi_url="/api/openapi.json",
    redoc_url="/api/redoc",
    contact={"name": "Real Debrid Vault"},
    license_info={"name": "Private"},
)

app.add_middleware(RequestLoggingMiddleware)
app.add_middleware(
    CORSMiddleware,
    allow_origins=["http://localhost:3000", "http://localhost:8766"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

app.include_router(movies_router)
app.include_router(playlist_router)
app.include_router(sync_router)

app.mount("/", StaticFiles(directory=str(ROOT), html=False), name="static")


if __name__ == "__main__":
    uvicorn.run(
        "real_debrid_vault.main:app",
        host="0.0.0.0",
        port=settings.server_port,
        reload=True,
        log_level="warning",
    )
