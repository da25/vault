from collections.abc import Sequence
from typing import Literal
from uuid import UUID

from sqlalchemy import RowMapping, func, select
from sqlalchemy.orm import Session

from real_debrid_vault.synchronization.models import (
    DebridConnection,
    DebridEntry,
    EntryMedia,
    Media,
    MediaType,
)

MediaSort = Literal["recent", "title"]


def list_media(
    session: Session, *, media_type: MediaType, sort: MediaSort, offset: int, limit: int, search: str
) -> list[Media]:
    recency = (
        select(EntryMedia.media_id, func.max(DebridEntry.added_at).label("newest"))
        .join(DebridEntry, DebridEntry.id == EntryMedia.entry_id)
        .join(DebridConnection)
        .where(DebridConnection.credentials.is_not(None))
        .group_by(EntryMedia.media_id)
        .subquery()
    )
    order = func.lower(Media.title) if sort == "title" else recency.c.newest.desc().nullslast()
    statement = (
        select(Media)
        .join(recency, recency.c.media_id == Media.id)
        .where(Media.type == media_type)
        .order_by(order, Media.id)
        .offset(offset)
        .limit(limit)
    )
    if search:
        statement = statement.where(Media.title.icontains(search, autoescape=True))
    return list(session.scalars(statement))


def list_debrid_entries(
    session: Session, media_id: UUID | None, *, offset: int = 0, limit: int | None = None
) -> Sequence[RowMapping]:
    statement = (
        select(DebridEntry.id, DebridEntry.name, DebridEntry.size_bytes, EntryMedia.video_resolution)
        .join(DebridConnection)
        .outerjoin(EntryMedia, EntryMedia.entry_id == DebridEntry.id)
        .where(DebridConnection.credentials.is_not(None))
    )
    if media_id is None:
        statement = statement.where(EntryMedia.entry_id.is_(None)).order_by(DebridEntry.id)
    else:
        statement = statement.where(EntryMedia.media_id == media_id).order_by(
            DebridEntry.size_bytes.desc(), DebridEntry.id
        )
    statement = statement.offset(offset)
    if limit is not None:
        statement = statement.limit(limit)
    return session.execute(statement).mappings().all()
