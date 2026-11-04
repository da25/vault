"""
api/sync.py — Sync and enrichment endpoints.

POST /api/sync         — full pipeline: rclone + structural DB transaction + background enrich
POST /api/sync/enrich  — re-run enrichment only (e.g. when TMDB was unavailable)
GET  /api/sync/status  — latest SyncRun with both structural_status + enrich_status
GET  /api/sync/history — last 20 SyncRuns
"""
import threading
from typing import Annotated

from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException
from sqlmodel import Session, select

from real_debrid_vault.database import get_session, engine
from real_debrid_vault.models import SyncRun, SyncRunRead
from real_debrid_vault.scanner.refresh import run_enrich, run_full_sync

router = APIRouter(prefix="/api/sync", tags=["sync"])

DbSession = Annotated[Session, Depends(get_session)]

_lock            = threading.Lock()
_sync_running    = False
_enrich_running  = False


# ── Background task wrappers ──────────────────────────────────────────────────

def _do_full_sync(sync_run_id: int) -> None:
    """Runs run_full_sync structural transaction, then run_enrich as Phase 6."""
    global _sync_running
    from sqlmodel import Session as _S
    try:
        # Phase 6: enrichment after the structural commit
        with _S(engine) as s:
            run_enrich(s, sync_run_id=sync_run_id)
    except Exception:
        pass
    finally:
        with _lock:
            _sync_running = False


def _do_enrich_only(sync_run_id: int) -> None:
    global _enrich_running
    from sqlmodel import Session as _S
    try:
        with _S(engine) as s:
            run_enrich(s, sync_run_id=sync_run_id)
    except Exception:
        pass
    finally:
        with _lock:
            _enrich_running = False


# ── Routes ────────────────────────────────────────────────────────────────────

@router.post(
    "",
    summary="Full sync — mirror rclone + build movie/version tables + enrich with TMDB",
)
def trigger_sync(session: DbSession, background_tasks: BackgroundTasks) -> dict:
    """
    Phases 1-5 run synchronously inside one SQLAlchemy transaction.
    Phase 6 (TMDB enrichment) runs as a background task after the commit.

    Poll `GET /api/sync/status` for progress on both phases.
    """
    global _sync_running
    with _lock:
        if _sync_running:
            raise HTTPException(409, "Sync already in progress")
        _sync_running = True

    # Run Phase 1-5 immediately (creates SyncRun row)
    try:
        sync_run = run_full_sync(session)
    except Exception as exc:
        with _lock:
            _sync_running = False
        raise HTTPException(500, f"Structural sync failed: {exc}") from exc

    # Phase 6: enrich in background
    background_tasks.add_task(_do_full_sync, sync_run.id)
    return {
        "ok":          True,
        "sync_run_id": sync_run.id,
        "message":     "Structural sync complete — enrichment running in background. Poll GET /api/sync/status.",
        "structural":  {"entries_added": sync_run.entries_added,
                        "movies_created": sync_run.movies_created},
    }


@router.post(
    "/enrich",
    summary="Re-run TMDB enrichment for movies without metadata",
)
def trigger_enrich(session: DbSession, background_tasks: BackgroundTasks) -> dict:
    """
    Re-runs Phase 6 only — useful when TMDB was unavailable during the last sync.
    Creates a new SyncRun row (structural_status=completed, enrich_status=pending).
    """
    global _enrich_running
    with _lock:
        if _enrich_running:
            raise HTTPException(409, "Enrichment already in progress")
        _enrich_running = True

    # Create a minimal SyncRun to track enrichment
    from real_debrid_vault.models import _now
    sr = SyncRun(structural_status="completed", enrich_status="pending")
    session.add(sr)
    session.commit()
    session.refresh(sr)

    background_tasks.add_task(_do_enrich_only, sr.id)
    return {"ok": True, "sync_run_id": sr.id, "message": "Enrichment started"}


@router.get("/status", response_model=SyncRunRead)
def sync_status(session: DbSession) -> SyncRun:
    """Latest SyncRun — includes both structural_status and enrich_status."""
    run = session.exec(select(SyncRun).order_by(SyncRun.started_at.desc()).limit(1)).first()
    if not run:
        raise HTTPException(404, "No sync runs yet")
    return run


@router.get("/history", response_model=list[SyncRunRead])
def sync_history(session: DbSession) -> list[SyncRun]:
    """Last 20 sync runs, most recent first."""
    return list(
        session.exec(select(SyncRun).order_by(SyncRun.started_at.desc()).limit(20)).all()
    )
