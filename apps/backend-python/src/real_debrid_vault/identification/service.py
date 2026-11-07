"""An entire disposable identification attempt, ending in one atomic accepted write."""

from datetime import date

import httpx
import structlog
from pydantic import BaseModel, Field
from pydantic_ai import Agent
from pydantic_ai.exceptions import UsageLimitExceeded
from starlette.concurrency import run_in_threadpool

from real_debrid_vault.config import get_settings
from real_debrid_vault.errors import AppError, ProviderError
from real_debrid_vault.identification.agent import Identification, Unresolved, identify
from real_debrid_vault.identification.tools import IdentificationContext
from real_debrid_vault.providers.http import decode, request_once
from real_debrid_vault.providers.tmdb import BASE, ArtResponse, Videos, image_url
from real_debrid_vault.synchronization.authorization import Authorization
from real_debrid_vault.synchronization.contracts import MediaDetails
from real_debrid_vault.synchronization.repository import SyncRepository
from real_debrid_vault.temporal.contracts import IdentifyEntryCommand

log = structlog.get_logger(__name__)


class TMDBMovieDetails(BaseModel):
    id: int = Field(gt=0)
    title: str = Field(min_length=1)
    imdb_id: str | None = None
    release_date: str = ""
    backdrop_path: str | None = None
    videos: Videos


async def fetch_media_details(http: httpx.AsyncClient, tmdb_id: int) -> MediaDetails:
    """Fetch authoritative details for the supported movie media type."""
    key = get_settings().tmdb_api_key.get_secret_value()
    if not key:
        raise AppError("tmdb_unconfigured", "Configure TMDB_API_KEY")
    response = await request_once(
        http,
        "TMDB",
        "GET",
        f"{BASE}/movie/{tmdb_id}",
        params={"api_key": key, "append_to_response": "videos"},
    )
    detail = decode(response, "TMDB", TMDBMovieDetails)
    if detail.id != tmdb_id:
        raise AppError("tmdb_identity_mismatch", "TMDB details returned a different identity")
    artwork = image_url(detail.backdrop_path, "w1280")
    fanart_key = get_settings().fanart_api_key.get_secret_value()
    if fanart_key:
        try:
            response = await request_once(
                http,
                "Fanart",
                "GET",
                f"https://webservice.fanart.tv/v3/movies/{tmdb_id}",
                params={"api_key": fanart_key},
            )
            if response.status_code != 404:
                art = decode(response, "Fanart", ArtResponse)
                allowed = [
                    a
                    for a in art.moviethumb
                    if a.url.startswith(
                        ("https://assets.fanart.tv/fanart/", "http://assets.fanart.tv/fanart/")
                    )
                ]
                chosen = max(allowed, key=lambda a: (a.lang == "en", a.likes, a.url), default=None)
                if chosen:
                    artwork = chosen.url.replace("http://", "https://", 1)
        except ProviderError as exc:
            log.warning("Optional artwork unavailable", operation={"tmdb_id": tmdb_id}, error=exc)
    trailers = [v for v in detail.videos.results if v.site == "YouTube" and v.type == "Trailer"]
    trailer = max(trailers, key=lambda v: (v.official, v.iso_639_1 == "en", v.key), default=None)
    try:
        year = date.fromisoformat(detail.release_date).year
    except ValueError:
        year = None
    accepted = MediaDetails(
        tmdb_id=detail.id,
        imdb_id=detail.imdb_id,
        title=detail.title,
        year=year,
        artwork_url=artwork,
        youtube_trailer_key=trailer.key if trailer else None,
    )
    log.info("Canonical media prepared", response=detail, accepted=accepted)
    return accepted


async def identify_entry(
    command: IdentifyEntryCommand,
    repository: SyncRepository,
    http: httpx.AsyncClient,
    agent: Agent[IdentificationContext, Identification],
    *,
    authorization: Authorization,
) -> None:
    snapshot = await run_in_threadpool(repository.snapshot, command, command.entry_id)
    if snapshot is None:
        log.info("Entry no longer needs identification", command=command)
        return
    with structlog.contextvars.bound_contextvars(entry=snapshot):
        try:
            try:
                result = await identify(
                    agent,
                    IdentificationContext(http, snapshot, authorization),
                    snapshot.name,
                    command.config.tool_call_limit,
                )
            except UsageLimitExceeded as exc:
                log.warning("Identification tool limit reached", entry=snapshot, error=exc)
                return
            if isinstance(result, Unresolved):
                log.info("Entry identification unresolved", entry=snapshot, result=result)
                return
            if result.media_type != "movie":
                log.info("Media type unsupported", entry=snapshot, result=result)
                return
            media = await fetch_media_details(http, result.tmdb_id)
            accepted_id = await run_in_threadpool(
                repository.accept_media, command.sync_epoch, snapshot, media, result.video_resolution
            )
            log.info(
                "Entry identification settled",
                entry=snapshot,
                result=result,
                media=media,
                accepted_id=accepted_id,
            )
        except Exception as exc:
            log.error("Entry identification failed", entry=snapshot, error=exc)
            raise
