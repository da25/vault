import threading
from typing import Annotated

from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException
from sqlmodel import Session, select

from real_debrid_vault.database import get_session
from real_debrid_vault.models import SyncRun, SyncRunRead
from real_debrid_vault.scanner.refresh import run_extract, run_sync

router = APIRouter(prefix="/api/sync", tags=["sync"])

DbSession = Annotated[Session, Depends(get_session)]

_lock      = threading.Lock()
_sync_running    = False
_extract_running = False


def _do_sync() -> None:
    global _sync_running
    from real_debrid_vault.database import engine
    from sqlmodel import Session as _S
    with _S(engine) as s:
        try:
            run_sync(s)
        finally:
            with _lock:
                _sync_running = False


def _do_extract() -> None:
    global _extract_running
    from real_debrid_vault.database import engine
    from sqlmodel import Session as _S
    with _S(engine) as s:
        try:
            run_extract(s)
        finally:
            with _lock:
                _extract_running = False


@router.post("", summary="Sync rclone → RealDebridEntry", response_model=dict)
def trigger_sync(background_tasks: BackgroundTasks) -> dict:
    """
    Scan the rclone remote and mirror its state into `real_debrid_entry`.

    - **Fast** (~5–10 s) — no TMDB calls, no title cleaning.
    - Upserts entries present in the scan (updates `last_seen_at`, `sync_count`).
    - Restores entries that reappear after being soft-deleted.
    - Soft-deletes entries no longer found in the remote.
    - Creates a `SyncRun` record immediately (status=`running`).

    Poll `GET /api/sync/status` to track progress.
    Run `POST /api/sync/extract` afterwards to enrich any new entries with TMDB metadata.
    """
    global _sync_running
    with _lock:
        if _sync_running:
            raise HTTPException(409, "Sync already in progress")
        _sync_running = True
    background_tasks.add_task(_do_sync)
    return {"ok": True, "message": "Sync started — poll GET /api/sync/status"}


@router.post("/extract", summary="Extract metadata → MediaMetadata (TMDB, new entries only)")
def trigger_extract(background_tasks: BackgroundTasks) -> dict:
    """
    For every active `RealDebridEntry` that has no `MediaMetadata` yet:

    1. Clean the raw `folder_name` to produce a `display_title`.
    2. Search TMDB for title + year → store poster, tmdb_id, overview.
    3. Set `is_primary=True` on the best streaming version per TMDB movie
       (selected by stream quality score: prefer x265/HEVC 3–16 GB).

    **Idempotent** — safe to run multiple times; only processes entries
    without existing metadata. Skips non-movie content (TV series, F1 races, etc.).
    """
    global _extract_running
    with _lock:
        if _extract_running:
            raise HTTPException(409, "Extract already in progress")
        _extract_running = True
    background_tasks.add_task(_do_extract)
    return {"ok": True, "message": "Extract started"}


@router.get("/status", response_model=SyncRunRead)
def sync_status(session: DbSession) -> SyncRun:
    run = session.exec(select(SyncRun).order_by(SyncRun.started_at.desc()).limit(1)).first()
    if not run:
        raise HTTPException(404, "No sync runs yet")
    return run


@router.get("/history", response_model=list[SyncRunRead])
def sync_history(session: DbSession) -> list[SyncRun]:
    return list(
        session.exec(select(SyncRun).order_by(SyncRun.started_at.desc()).limit(20)).all()
    )
