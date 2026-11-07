"""Validated domain inputs; no ORM objects, credentials, or clients cross execution boundaries."""

from uuid import UUID

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field

from real_debrid_vault.synchronization.models import EntryStatus, MediaType


class Value(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)


class SyncRequest(Value):
    connection_ids: frozenset[UUID] = Field(min_length=1)


class ConnectionSpec(Value):
    connection_id: UUID
    generation: UUID


class SyncScope(Value):
    connections: tuple[ConnectionSpec, ...] = Field(min_length=1)
    sync_epoch: int = Field(gt=0)


class SourceEntry(Value):
    source_id: str = Field(min_length=1)
    name: str = Field(min_length=1)
    hash: str | None = None
    size_bytes: int = Field(ge=0)
    status: EntryStatus
    added_at: AwareDatetime | None = None
    completed_at: AwareDatetime | None = None


class ScanAttempt(Value):
    connection: ConnectionSpec
    sync_epoch: int = Field(gt=0)
    scan_id: UUID
    attempt: int = Field(gt=0)


class EntryBatch(Value):
    entry_ids: tuple[UUID, ...] = ()
    next_cursor: UUID | None = None
    has_more: bool = False


class EntrySnapshot(Value):
    entry_id: UUID
    source_id: str
    connection_id: UUID
    generation: UUID
    name: str


class MediaDetails(Value):
    type: MediaType = "movie"
    tmdb_id: int = Field(gt=0)
    imdb_id: str | None = None
    title: str = Field(min_length=1)
    year: int | None = None
    artwork_url: str | None = None
    youtube_trailer_key: str | None = None
