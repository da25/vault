"""api/health.py — Liveness + readiness probe."""
from typing import Annotated

import structlog
from fastapi import APIRouter, Depends
from sqlalchemy import func
from sqlmodel import Session, select

from real_debrid_vault.api.auth import get_active_connection
from real_debrid_vault.database import get_session

router = APIRouter(tags=["health"])
logger = structlog.get_logger(__name__)

DbSession = Annotated[Session, Depends(get_session)]


@router.get("/health", summary="Liveness + readiness probe")
def health(session: DbSession) -> dict:
    """
    Returns 200 when the app is up and the DB is reachable.
    Used by Cloud Run health checks and CI wait loops.
    """
    session.exec(select(func.current_timestamp()))
    connected = bool(get_active_connection(session))
    logger.debug("health.check", db="ok", rd_connected=connected)
    return {"status": "ok", "db": "ok", "rd_connected": connected}
