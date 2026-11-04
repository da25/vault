"""
api/movies.py — Movie browser endpoints.

Reads from merged two-layer schema:
  Movie (canonical entity with TMDB fields) → MovieVersion (priority-ordered)
  → RealDebridEntry (best version, where priority=1)

Single join returns everything the UI needs — no second API call.
"""
from typing import Annotated, Literal

import structlog
from fastapi import APIRouter, Depends, HTTPException
from sqlalchemy import func
from sqlmodel import Session, col, select

from real_debrid_vault.config import get_settings
from real_debrid_vault.database import get_session
from real_debrid_vault.models import Movie, MovieResponse, MovieVersion, RealDebridEntry

router   = APIRouter(prefix="/api/movies", tags=["movies"])
logger   = structlog.get_logger(__name__)
settings = get_settings()


def _stream_url(entry: RealDebridEntry) -> str:
    """Derive stream URL at query time — always routes through on-demand unrestrict."""
    return f"{settings.public_base_url}/api/stream/{entry.id}"


DbSession = Annotated[Session, Depends(get_session)]


def _build_response(movie: Movie, entry: RealDebridEntry, version_count: int) -> MovieResponse:
    return MovieResponse(
        movie_id            = movie.id,
        is_active           = movie.is_active,
        version_count       = version_count or 1,
        stream_url          = _stream_url(entry),
        file_size           = entry.file_size,
        rd_modified_at      = entry.rd_modified_at,
        folder_name         = entry.folder_name,
        parsed_title        = movie.parsed_title or entry.folder_name,
        title               = movie.title or movie.parsed_title or entry.folder_name,
        year                = movie.year,
        poster              = movie.poster,
        tmdb_id             = movie.tmdb_id,
        overview            = movie.overview,
        director            = movie.director,
        runtime             = movie.runtime,
        genres              = [g.strip() for g in movie.genres.split(",")] if movie.genres else [],
        vote_average        = movie.vote_average,
        tagline             = movie.tagline,
        backdrop_url        = movie.backdrop_url,
        youtube_trailer_key = movie.youtube_trailer_key,
        fanart_thumb_url    = movie.fanart_thumb_url,
    )


@router.get("", response_model=list[MovieResponse])
def list_movies(
    session: DbSession,
    sort:    Literal["added", "title"] = "added",
) -> list[MovieResponse]:
    """
    Returns all active movies. Joins Movie → best MovieVersion (priority=1)
    → RealDebridEntry. All TMDB data is on Movie directly — no MovieMetadata join.
    """
    # Version count subquery
    vc = (
        select(MovieVersion.movie_id, func.count(MovieVersion.id).label("vc"))
        .group_by(MovieVersion.movie_id)
        .subquery()
    )

    # Best entry subquery: lowest entry_id among priority=1 versions, one per movie
    best = (
        select(MovieVersion.movie_id,
               func.min(MovieVersion.entry_id).label("entry_id"))
        .where(MovieVersion.priority == 1)
        .group_by(MovieVersion.movie_id)
        .subquery()
    )

    rows = session.exec(
        select(Movie, RealDebridEntry, vc.c.vc)
        .join(best,            best.c.movie_id  == Movie.id)
        .join(RealDebridEntry, RealDebridEntry.id == best.c.entry_id)
        .outerjoin(vc,         vc.c.movie_id    == Movie.id)
        .where(Movie.is_active == True)  # noqa: E712
    ).all()

    if sort == "title":
        rows = sorted(rows, key=lambda r: r[0].title or "")
    else:
        rows = sorted(rows, key=lambda r: r[1].rd_modified_at, reverse=True)

    result = [_build_response(movie, entry, vc_count) for movie, entry, vc_count in rows]
    logger.info("movies.list", count=len(result), sort=sort)
    return result


@router.get("/{movie_id}", response_model=MovieResponse)
def get_movie(movie_id: int, session: DbSession) -> MovieResponse:
    """Single movie by id. Uses priority=1 version for streaming."""
    movie = session.get(Movie, movie_id)
    if not movie:
        raise HTTPException(404, "Movie not found")

    best_mv = session.exec(
        select(MovieVersion)
        .where(MovieVersion.movie_id == movie_id, MovieVersion.priority == 1)
    ).first()
    if not best_mv:
        raise HTTPException(404, "No ranked version for this movie — run sync to rank versions")

    entry = session.get(RealDebridEntry, best_mv.entry_id)
    if not entry:
        raise HTTPException(404, "Best entry not found")

    vc = session.exec(
        select(func.count(MovieVersion.id)).where(MovieVersion.movie_id == movie_id)
    ).one()
    return _build_response(movie, entry, vc)


@router.get("/versions/{movie_id}", response_model=list[dict])
def get_versions(movie_id: int, session: DbSession) -> list[dict]:
    """All versions for a movie, ordered by priority (1=best first, NULL last)."""
    rows = session.exec(
        select(MovieVersion, RealDebridEntry)
        .join(RealDebridEntry, RealDebridEntry.id == MovieVersion.entry_id)
        .where(MovieVersion.movie_id == movie_id)
        .order_by(MovieVersion.priority.asc().nullslast())
    ).all()
    return [
        {
            "entry_id":    mv.entry_id,
            "priority":    mv.priority,
            "file_size":   entry.file_size,
            "quality":     entry.quality,
            "codec":       entry.codec,
            "edition":     entry.edition,
            "folder_name": entry.folder_name,
            "stream_url":  _stream_url(entry),
        }
        for mv, entry in rows
    ]
