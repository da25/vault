"""Normalized inventory, accepted media, and connection-scoped sync permissions."""

from datetime import datetime
from typing import Literal
from uuid import UUID

from sqlalchemy import (
    BigInteger,
    Boolean,
    CheckConstraint,
    DateTime,
    Enum,
    ForeignKey,
    Index,
    Sequence,
    Text,
    UniqueConstraint,
    text,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column

Provider = Literal["real_debrid"]
EntryStatus = Literal["downloaded"]
MediaType = Literal["movie"]


class Base(DeclarativeBase):
    pass


sync_epoch_sequence = Sequence(
    "sync_epoch_seq",
    start=1,
    increment=1,
    cache=1,
    cycle=False,
    data_type=BigInteger(),
    metadata=Base.metadata,
)


class DebridConnection(Base):
    __tablename__ = "debrid_connection"
    __table_args__ = (
        UniqueConstraint("provider", "account_id", name="uq_debrid_connection_account"),
        CheckConstraint("sync_epoch >= 0", name="ck_debrid_connection_sync_epoch"),
        CheckConstraint("scan_attempt >= 0", name="ck_debrid_connection_scan_attempt"),
        CheckConstraint(
            "(scan_attempt = 0 AND scan_id IS NULL) OR (scan_attempt > 0 AND scan_id IS NOT NULL)",
            name="ck_debrid_connection_scan_marker",
        ),
    )

    id: Mapped[UUID] = mapped_column(primary_key=True, server_default=text("uuidv7()"))
    provider: Mapped[Provider] = mapped_column(Enum("real_debrid", name="debrid_provider"))
    account_id: Mapped[str] = mapped_column(Text)
    username: Mapped[str | None] = mapped_column(Text)
    generation: Mapped[UUID] = mapped_column(server_default=text("uuidv7()"))
    credentials: Mapped[dict[str, str] | None] = mapped_column(JSONB(none_as_null=True))
    expires_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    sync_epoch: Mapped[int] = mapped_column(BigInteger, server_default=text("0"))
    scan_attempt: Mapped[int] = mapped_column(server_default=text("0"))
    scan_id: Mapped[UUID | None]
    writes_allowed: Mapped[bool] = mapped_column(Boolean, server_default=text("false"))


class DebridEntry(Base):
    __tablename__ = "debrid_entry"
    __table_args__ = (
        UniqueConstraint("connection_id", "source_id", name="uq_debrid_entry_source"),
        CheckConstraint("size_bytes >= 0", name="ck_debrid_entry_size"),
        Index("ix_debrid_entry_scan", "connection_id", "last_seen_scan_id"),
    )

    id: Mapped[UUID] = mapped_column(primary_key=True, server_default=text("uuidv7()"))
    connection_id: Mapped[UUID] = mapped_column(ForeignKey("debrid_connection.id"))
    source_id: Mapped[str] = mapped_column(Text)
    name: Mapped[str] = mapped_column(Text)
    hash: Mapped[str | None] = mapped_column(Text)
    size_bytes: Mapped[int] = mapped_column(BigInteger)
    status: Mapped[EntryStatus] = mapped_column(Enum("downloaded", name="entry_status"))
    added_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    last_seen_scan_id: Mapped[UUID]


class Media(Base):
    __tablename__ = "media"
    __table_args__ = (
        UniqueConstraint("type", "tmdb_id", name="uq_media_tmdb"),
        CheckConstraint("tmdb_id > 0", name="ck_media_tmdb_id"),
    )

    id: Mapped[UUID] = mapped_column(primary_key=True, server_default=text("uuidv7()"))
    type: Mapped[MediaType] = mapped_column(Enum("movie", name="media_type"))
    tmdb_id: Mapped[int]
    imdb_id: Mapped[str | None] = mapped_column(Text)
    title: Mapped[str] = mapped_column(Text)
    year: Mapped[int | None]
    artwork_url: Mapped[str | None] = mapped_column(Text)
    youtube_trailer_key: Mapped[str | None] = mapped_column(Text)


class EntryMedia(Base):
    __tablename__ = "entry_media"
    __table_args__ = (Index("ix_entry_media_media", "media_id"),)

    entry_id: Mapped[UUID] = mapped_column(
        ForeignKey("debrid_entry.id", ondelete="CASCADE"), primary_key=True
    )
    media_id: Mapped[UUID] = mapped_column(ForeignKey("media.id"))
    video_resolution: Mapped[str | None] = mapped_column(Text)
