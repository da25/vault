import asyncio
from itertools import batched
from typing import Annotated, Literal
from uuid import UUID

import structlog
from fastapi import APIRouter
from fastapi.responses import PlainTextResponse, RedirectResponse
from pydantic import BaseModel, Field, PositiveInt
from starlette.concurrency import run_in_threadpool

from real_debrid_vault.api.deps import ServicesDep
from real_debrid_vault.config import get_settings
from real_debrid_vault.errors import ProviderError
from real_debrid_vault.playback import (
    Playable,
    check_playable,
    check_playables,
    launch_iina,
    media_entries,
    resolve,
    video_size,
)

router = APIRouter(prefix="/api", tags=["playback"])
PRIVATE = {"Cache-Control": "no-store", "Referrer-Policy": "no-referrer"}
log = structlog.get_logger(__name__)


class PlayInput(BaseModel):
    entry_id: UUID
    file_id: PositiveInt | None = None


class PlaybackReady(BaseModel):
    status: Literal["ready"]
    launched: bool
    playlist_url: str


class FileChoice(BaseModel):
    id: int
    path: str
    bytes: int


class ChooseFile(BaseModel):
    status: Literal["choose_file"]
    files: list[FileChoice]


PlayResult = Annotated[PlaybackReady | ChooseFile, Field(discriminator="status")]


class EntrySize(BaseModel):
    entry_id: UUID
    bytes: int | None


@router.get("/media/{media_id}/entry-sizes")
async def entry_sizes(media_id: UUID, resources: ServicesDep) -> list[EntrySize]:
    options = await run_in_threadpool(media_entries, media_id)

    async def measure(entry: Playable) -> EntrySize:
        try:
            size = await video_size(resources.authorization, entry)
        except ProviderError as exc:
            if not exc.retryable:
                raise
            log.warning("Video size unavailable", entry=entry, error=exc)
            size = None
        return EntrySize(entry_id=entry.id, bytes=size)

    result = []
    for batch in batched(options, 4):
        result.extend(await asyncio.gather(*(measure(entry) for entry in batch)))
    await run_in_threadpool(check_playables, options)
    return result


@router.post("/play")
async def play(body: PlayInput, resources: ServicesDep) -> PlayResult:
    settings = get_settings()
    entry = await run_in_threadpool(check_playable, body.entry_id)
    target = await resolve(resources.authorization, entry, body.file_id)
    if isinstance(target, list):
        return ChooseFile(
            status="choose_file", files=[FileChoice(id=f.id, path=f.path, bytes=f.bytes) for f in target]
        )
    tickets = resources.tickets
    key = tickets.prepare(entry, target)
    ticket = tickets.issue(entry.connection, "playlist", key)
    url = f"{settings.playback_origin}/api/playlist/{ticket}.m3u8"
    if settings.iina_enabled:
        await run_in_threadpool(launch_iina, url)
    return PlaybackReady(status="ready", launched=settings.iina_enabled, playlist_url=url)


@router.get("/playlist/{ticket}.m3u8", include_in_schema=False)
async def playlist(ticket: str, resources: ServicesDep) -> PlainTextResponse:
    tickets = resources.tickets
    connection, key = tickets.validate("playlist", ticket)
    prepared = tickets.get(key)
    await run_in_threadpool(check_playable, prepared.entry_id, connection)
    stream_ticket = tickets.issue(connection, "stream", key)
    url = f"{get_settings().playback_origin}/api/stream/{stream_ticket}"
    # M3U uses one line per title; forbid embedded playlist directives through a title newline.
    title = " ".join(prepared.title.splitlines())
    return PlainTextResponse(
        f"#EXTM3U\n#EXTINF:-1,{title}\n{url}\n",
        media_type="audio/x-mpegurl",
        headers={**PRIVATE, "Content-Disposition": 'attachment; filename="vault.m3u8"'},
    )


@router.api_route("/stream/{ticket}", methods=["GET", "HEAD"], include_in_schema=False)
async def stream(ticket: str, resources: ServicesDep) -> RedirectResponse:
    connection, key = resources.tickets.validate("stream", ticket)
    prepared = resources.tickets.get(key)
    await run_in_threadpool(check_playable, prepared.entry_id, connection)
    return RedirectResponse(prepared.url, status_code=307, headers=PRIVATE)
