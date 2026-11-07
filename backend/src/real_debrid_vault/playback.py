import secrets
import subprocess
from dataclasses import dataclass
from pathlib import PurePosixPath
from typing import Literal
from urllib.parse import urlsplit
from uuid import UUID

from cachetools import TTLCache
from itsdangerous import BadData, URLSafeTimedSerializer
from sqlalchemy import select
from sqlalchemy.orm import Session
from starlette.concurrency import run_in_threadpool

from real_debrid_vault.database import engine
from real_debrid_vault.errors import AppError, ProviderError
from real_debrid_vault.providers.real_debrid import TorrentFile, unrestrict
from real_debrid_vault.synchronization.authorization import Authorization
from real_debrid_vault.synchronization.contracts import ConnectionSpec
from real_debrid_vault.synchronization.models import DebridConnection, DebridEntry, EntryMedia

VIDEO_SUFFIXES = {".mkv", ".mp4", ".m4v", ".avi", ".mov", ".webm", ".ts", ".m2ts", ".wmv"}
TICKET_LIFETIME = 900
TicketPurpose = Literal["playlist", "stream"]


@dataclass(frozen=True)
class Playable:
    id: UUID
    name: str
    source_id: str
    connection: ConnectionSpec


@dataclass(frozen=True)
class PreparedPlayback:
    entry_id: UUID
    title: str
    url: str


class Tickets:
    def __init__(self):
        self.serializer = URLSafeTimedSerializer(secrets.token_bytes(32), salt="vault-playback")
        self.prepared: TTLCache[str, PreparedPlayback] = TTLCache(maxsize=128, ttl=TICKET_LIFETIME)

    def prepare(self, entry: Playable, url: str) -> str:
        key = secrets.token_urlsafe(18)
        self.prepared[key] = PreparedPlayback(entry.id, entry.name, url)
        return key

    def issue(self, connection: ConnectionSpec, action: TicketPurpose, key: str) -> str:
        return self.serializer.dumps([str(connection.connection_id), str(connection.generation), action, key])

    def validate(self, action: TicketPurpose, ticket: str) -> tuple[ConnectionSpec, str]:
        if len(ticket) <= 512:
            try:
                value = self.serializer.loads(ticket, max_age=TICKET_LIFETIME)
                match value:
                    case [str(connection_id), str(generation), purpose, str(key)] if purpose == action:
                        return ConnectionSpec(
                            connection_id=UUID(connection_id), generation=UUID(generation)
                        ), key
            except (BadData, ValueError):
                pass
        raise AppError("invalid_ticket", "Playback link expired or invalid")

    def get(self, key: str) -> PreparedPlayback:
        prepared = self.prepared.get(key)
        if prepared is None:
            raise AppError("invalid_ticket", "Playback link expired or invalid")
        return prepared


def playables(
    session: Session, *, media_id: UUID | None = None, entry_ids: tuple[UUID, ...] = ()
) -> list[Playable]:
    statement = (
        select(DebridEntry, DebridConnection.generation)
        .join(EntryMedia, EntryMedia.entry_id == DebridEntry.id)
        .join(DebridConnection, DebridConnection.id == DebridEntry.connection_id)
        .where(DebridConnection.credentials.is_not(None))
        .order_by(DebridEntry.size_bytes.desc(), DebridEntry.id)
    )
    statement = (
        statement.where(EntryMedia.media_id == media_id)
        if media_id is not None
        else statement.where(DebridEntry.id.in_(entry_ids))
    )
    return [
        Playable(
            entry.id,
            entry.name,
            entry.source_id,
            ConnectionSpec(connection_id=entry.connection_id, generation=generation),
        )
        for entry, generation in session.execute(statement)
    ]


def media_entries(media_id: UUID) -> list[Playable]:
    with Session(engine) as session:
        return playables(session, media_id=media_id)


def check_playable(entry_id: UUID, expected: ConnectionSpec | None = None) -> Playable:
    with Session(engine) as session:
        entries = playables(session, entry_ids=(entry_id,))
    if not entries:
        raise AppError("unavailable_entry", "This entry is no longer available")
    entry = entries[0]
    if expected is not None and entry.connection != expected:
        raise AppError("connection_changed", "The connection changed")
    return entry


def check_playables(expected: list[Playable]) -> None:
    if not expected:
        return
    with Session(engine) as session:
        current = {
            entry.id: entry.connection
            for entry in playables(session, entry_ids=tuple(entry.id for entry in expected))
        }
    for entry in expected:
        if entry.id not in current:
            raise AppError("unavailable_entry", "This entry is no longer available")
        if current[entry.id] != entry.connection:
            raise AppError("connection_changed", "The connection changed")


async def resolve(
    authorization: Authorization, entry: Playable, file_id: int | None
) -> str | list[TorrentFile]:
    info = await authorization.torrent_info(entry.connection, entry.source_id)
    selected = [file for file in info.files if file.selected == 1]
    if len(selected) != len(info.links):
        raise AppError("ambiguous_files", "Real-Debrid did not provide a link for each selected file")
    videos = [(file, link) for file, link in zip(selected, info.links, strict=True) if is_video(file)]
    if not videos:
        raise AppError("no_video", "No selected video was found in this debrid entry")
    result: str | list[TorrentFile]
    if file_id is None and len(videos) > 1:
        result = [file for file, _ in videos]
    else:
        chosen = (
            videos[0] if file_id is None else next((pair for pair in videos if pair[0].id == file_id), None)
        )
        if chosen is None:
            raise AppError("file_unavailable", "That file is no longer available in this debrid entry")
        file, link = chosen
        unrestricted = await authorization.authorized(
            entry.connection, lambda token: unrestrict(authorization.http, token, link)
        )
        try:
            url = urlsplit(unrestricted.download)
        except ValueError:
            raise ProviderError("Real-Debrid") from None
        if len(selected) > 1 and PurePosixPath(file.path).name != unrestricted.filename:
            raise AppError("ambiguous_files", "Real-Debrid returned a link for a different file")
        if url.scheme != "https" or not url.hostname or url.username or url.password:
            raise ProviderError("Real-Debrid")
        result = unrestricted.download
    await run_in_threadpool(check_playable, entry.id, entry.connection)
    return result


def launch_iina(url: str) -> None:
    try:
        subprocess.run(
            ["/usr/bin/open", "-a", "IINA", url],
            check=True,
            timeout=8,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
    except (OSError, subprocess.SubprocessError):
        raise AppError("iina_launch_failed", "Could not open IINA. Check that IINA is installed.") from None


def is_video(file: TorrentFile) -> bool:
    """Recognize a file format; do not guess media identity or exclude names like 'sample'."""
    return file.selected == 1 and PurePosixPath(file.path).suffix.casefold() in VIDEO_SUFFIXES


async def video_size(authorization: Authorization, entry: Playable) -> int | None:
    info = await authorization.torrent_info(entry.connection, entry.source_id)
    videos = [file for file in info.files if is_video(file)]
    return videos[0].bytes if len(videos) == 1 else None
