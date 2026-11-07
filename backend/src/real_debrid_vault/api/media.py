"""Read supported media and their connected debrid entries."""

from collections.abc import Sequence
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Query
from pydantic import BaseModel, ConfigDict
from sqlalchemy import RowMapping

from real_debrid_vault.api.deps import DbSession
from real_debrid_vault.media import queries
from real_debrid_vault.synchronization.models import Media, MediaType

router = APIRouter(prefix="/api", tags=["media"])


class MediaSummary(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: UUID
    type: MediaType
    tmdb_id: int
    title: str
    year: int | None
    artwork_url: str | None
    youtube_trailer_key: str | None


class DebridEntrySummary(BaseModel):
    id: UUID
    name: str
    size_bytes: int
    video_resolution: str | None


@router.get("/media", response_model=list[MediaSummary])
def list_media(
    session: DbSession,
    media_type: Annotated[MediaType, Query(alias="type")] = "movie",
    sort: queries.MediaSort = "recent",
    search: Annotated[str, Query(max_length=150)] = "",
    offset: Annotated[int, Query(ge=0)] = 0,
    limit: Annotated[int, Query(ge=1, le=100)] = 48,
) -> list[Media]:
    return queries.list_media(
        session, media_type=media_type, sort=sort, offset=offset, limit=limit, search=search
    )


@router.get("/media/{media_id}/entries", response_model=list[DebridEntrySummary])
def list_media_entries(media_id: UUID, session: DbSession) -> Sequence[RowMapping]:
    return queries.list_debrid_entries(session, media_id)


@router.get("/entries/unlinked", response_model=list[DebridEntrySummary])
def list_unlinked_entries(
    session: DbSession,
    offset: Annotated[int, Query(ge=0)] = 0,
    limit: Annotated[int, Query(ge=1, le=100)] = 48,
) -> Sequence[RowMapping]:
    return queries.list_debrid_entries(session, None, offset=offset, limit=limit)
