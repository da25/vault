from typing import Annotated, Literal

import structlog
from fastapi import APIRouter, Depends, HTTPException
from sqlmodel import Session, col, select

from real_debrid_vault.database import get_session
from real_debrid_vault.models import MediaMetadata, MovieRead, RealDebridEntry

router = APIRouter(prefix="/api/movies", tags=["movies"])
logger = structlog.get_logger(__name__)

DbSession = Annotated[Session, Depends(get_session)]


@router.get("", response_model=list[MovieRead])
def list_movies(
    session:         DbSession,
    include_deleted: bool                      = False,
    sort:            Literal["added", "title"] = "added",
    primary_only:    bool                      = True,
) -> list[MovieRead]:
    """
    Returns the joined view of entries + metadata.
    By default only primary versions (one per TMDB movie).
    """
    query = (
        select(RealDebridEntry, MediaMetadata)
        .join(MediaMetadata, MediaMetadata.entry_id == RealDebridEntry.id)
    )
    if not include_deleted:
        query = query.where(RealDebridEntry.is_deleted == False)  # noqa: E712
    if primary_only:
        query = query.where(MediaMetadata.is_primary == True)  # noqa: E712

    if sort == "title":
        query = query.order_by(MediaMetadata.title)
    else:
        query = query.order_by(col(RealDebridEntry.rd_modified_at).desc())

    rows = session.exec(query).all()
    result = [
        MovieRead(
            entry_id       = entry.id,
            folder_name    = entry.folder_name,
            stream_url     = entry.stream_url,
            rd_modified_at = entry.rd_modified_at,
            file_size      = entry.file_size,
            display_title  = meta.display_title,
            title          = meta.title,
            year           = meta.year,
            poster         = meta.poster,
            tmdb_id        = meta.tmdb_id,
            overview       = meta.overview,
            is_primary     = meta.is_primary,
            is_deleted     = entry.is_deleted,
        )
        for entry, meta in rows
    ]
    logger.info("movies.list", count=len(result), sort=sort,
                include_deleted=include_deleted, primary_only=primary_only)
    return result


@router.get("/entries", response_model=list[dict])
def list_entries(session: DbSession, include_deleted: bool = False) -> list[dict]:
    """Raw RealDebridEntry rows — no metadata join."""
    query = select(RealDebridEntry)
    if not include_deleted:
        query = query.where(RealDebridEntry.is_deleted == False)  # noqa: E712
    entries = session.exec(query.order_by(col(RealDebridEntry.rd_modified_at).desc())).all()
    return [e.model_dump() for e in entries]


@router.get("/{entry_id}", response_model=MovieRead)
def get_movie(entry_id: int, session: DbSession) -> MovieRead:
    entry = session.get(RealDebridEntry, entry_id)
    if not entry:
        raise HTTPException(404, "Entry not found")
    meta = session.exec(
        select(MediaMetadata).where(MediaMetadata.entry_id == entry_id)
    ).first()
    if not meta:
        raise HTTPException(404, "Metadata not extracted yet — run POST /api/extract first")
    return MovieRead(
        entry_id       = entry.id,
        folder_name    = entry.folder_name,
        stream_url     = entry.stream_url,
        rd_modified_at = entry.rd_modified_at,
        file_size      = entry.file_size,
        display_title  = meta.display_title,
        title          = meta.title,
        year           = meta.year,
        poster         = meta.poster,
        tmdb_id        = meta.tmdb_id,
        overview       = meta.overview,
        is_primary     = meta.is_primary,
        is_deleted     = entry.is_deleted,
    )
