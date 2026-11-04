"""
api/tmdb.py — TMDB detail endpoint.

Fetches and caches rich TMDB data (runtime, genres, director, tagline, backdrop,
youtube_trailer_key, fanart_thumb_url) on first hover per tmdb_id, stored directly on Movie.
Subsequent requests return cached data without hitting TMDB again.

API keys never leave the server.
"""
import asyncio
import json
from datetime import datetime, timedelta, timezone
from typing import Annotated

import httpx
import structlog
from fastapi import APIRouter, Depends, HTTPException
from sqlmodel import Session, select

from real_debrid_vault.config import get_settings
from real_debrid_vault.database import get_session
from real_debrid_vault.models import Movie, TMDBDetailRead

router   = APIRouter(prefix="/api/tmdb", tags=["tmdb"])
logger   = structlog.get_logger(__name__)
settings = get_settings()

_TMDB_BASE     = "https://api.themoviedb.org/3"
_BACKDROP_BASE = "https://image.tmdb.org/t/p/w1280"
_FANART_BASE   = "https://webservice.fanart.tv/v3/movies"
_CACHE_TTL     = timedelta(days=7)

DbSession = Annotated[Session, Depends(get_session)]


def _movie_to_read(movie: Movie) -> TMDBDetailRead:
    return TMDBDetailRead(
        tmdb_id             = movie.tmdb_id,
        runtime             = movie.runtime,
        genres              = json.loads(movie.genres) if movie.genres else [],
        vote_average        = movie.vote_average,
        tagline             = movie.tagline,
        director            = movie.director,
        backdrop_url        = movie.backdrop_url,
        youtube_trailer_key = movie.youtube_trailer_key,
        enriched_at         = movie.enriched_at,
    )


async def _fetch_fanart_thumb(client: httpx.AsyncClient, tmdb_id: int, api_key: str) -> str | None:
    """Fetch the best-liked moviethumb from Fanart.tv — horizontal designed poster."""
    if not api_key:
        return None
    try:
        r = await client.get(
            f"{_FANART_BASE}/{tmdb_id}",
            params={"api_key": api_key},
            timeout=8,
        )
        if r.status_code != 200:
            return None
        thumbs = r.json().get("moviethumb", [])
        if not thumbs:
            return None
        # Prefer English; pick highest likes
        en_thumbs  = [t for t in thumbs if t.get("lang") == "en"]
        candidates = en_thumbs if en_thumbs else thumbs
        best = max(candidates, key=lambda t: int(t.get("likes", 0)))
        return best.get("url")
    except Exception as exc:
        logger.debug("fanart.fetch_failed", tmdb_id=tmdb_id, error=str(exc))
        return None


@router.get("/{tmdb_id}", response_model=TMDBDetailRead,
            summary="Get TMDB detail (runtime, genres, trailer key, fanart thumb) — cached on Movie")
async def get_tmdb_detail(tmdb_id: int, session: DbSession) -> TMDBDetailRead:
    """
    Return rich TMDB+Fanart.tv detail for a movie. Data lives on Movie directly.
    Fetches on first hover (or when cache > 7 days).
    Four parallel calls: TMDB /movie, /credits, /videos + Fanart.tv moviethumb.
    """
    api_key     = settings.tmdb_api_key
    fanart_key  = settings.fanart_api_key
    if not api_key:
        raise HTTPException(503, "TMDB_API_KEY not configured")

    movie = session.exec(select(Movie).where(Movie.tmdb_id == tmdb_id)).first()
    if not movie:
        raise HTTPException(404, f"No Movie found for tmdb_id={tmdb_id}. Run POST /api/sync first.")

    # Return cached if fresh
    if movie.runtime is not None and movie.enriched_at:
        age = datetime.now(timezone.utc) - movie.enriched_at.replace(tzinfo=timezone.utc)
        if age < _CACHE_TTL:
            logger.debug("tmdb.cache.hit", tmdb_id=tmdb_id)
            return _movie_to_read(movie)
        logger.info("tmdb.cache.stale", tmdb_id=tmdb_id, age_hours=age.total_seconds() / 3600)

    # Four parallel calls: TMDB detail + credits + videos + Fanart.tv thumb
    try:
        async with httpx.AsyncClient(timeout=10) as client:
            detail_r, credits_r, videos_r, fanart_url = await asyncio.gather(
                client.get(f"{_TMDB_BASE}/movie/{tmdb_id}",        params={"api_key": api_key}),
                client.get(f"{_TMDB_BASE}/movie/{tmdb_id}/credits", params={"api_key": api_key}),
                client.get(f"{_TMDB_BASE}/movie/{tmdb_id}/videos",  params={"api_key": api_key}),
                _fetch_fanart_thumb(client, tmdb_id, fanart_key),
            )
        detail  = detail_r.json()
        credits = credits_r.json()
        videos  = videos_r.json().get("results", []) if videos_r.status_code == 200 else []
    except Exception as exc:
        logger.error("tmdb.fetch_error", tmdb_id=tmdb_id, error=str(exc), exc_info=True)
        raise HTTPException(502, f"TMDB fetch failed: {exc}") from exc

    genres   = [g["name"] for g in detail.get("genres", [])]
    director = next(
        (c["name"] for c in credits.get("crew", []) if c.get("job") == "Director"),
        None,
    )
    backdrop = detail.get("backdrop_path")
    trailer  = next(
        (v for v in videos if v["type"] == "Trailer" and v["site"] == "YouTube" and v.get("official")),
        next((v for v in videos if v["type"] == "Trailer" and v["site"] == "YouTube"), None),
    )

    # Update Movie
    movie.runtime             = detail.get("runtime")
    movie.genres              = json.dumps(genres)
    movie.vote_average        = detail.get("vote_average")
    movie.tagline             = detail.get("tagline") or None
    movie.director            = director
    movie.backdrop_url        = f"{_BACKDROP_BASE}{backdrop}" if backdrop else None
    movie.youtube_trailer_key = trailer["key"] if trailer else None
    movie.fanart_thumb_url    = fanart_url
    movie.enriched_at         = datetime.now(timezone.utc)
    movie.updated_at          = datetime.now(timezone.utc)
    session.add(movie)
    session.commit()

    logger.info("tmdb.fetched_and_cached",
                tmdb_id=tmdb_id, title=movie.title,
                runtime=movie.runtime, genres=genres,
                director=director,
                youtube_key=movie.youtube_trailer_key,
                fanart_thumb=bool(fanart_url))
    return _movie_to_read(movie)
