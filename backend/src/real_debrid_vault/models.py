"""
models.py — SQLModel table definitions.

Two-layer architecture:
  RealDebridEntry  → raw Real-Debrid mirror (Layer 1)
                     one row per TORRENT FOLDER (not per file)
                     + parsed fields (Ollama intermediate data)
  Movie            → canonical film entity (Layer 2)
                     absorbs TMDB enrichment — one row per unique film
  MovieVersion     → junction: Movie ↔ RealDebridEntry, with priority ordering
  SyncRun          → sync operation history
  RDConnection     → OAuth credentials
"""
import json
from datetime import datetime, timezone
from typing import Optional

from sqlalchemy import (
    Boolean,
    Column,
    DateTime,
    Float,
    ForeignKey,
    Integer,
    String,
    UniqueConstraint,
)
from sqlmodel import Field, SQLModel


def _now() -> datetime:
    return datetime.now(timezone.utc)


class TimestampMixin(SQLModel):
    created_at: datetime = Field(
        sa_column=Column(DateTime, default=_now, nullable=False)
    )
    updated_at: datetime = Field(
        sa_column=Column(DateTime, default=_now, onupdate=_now, nullable=False)
    )


# ── Layer 1: Raw Real-Debrid mirror ───────────────────────────────────────────

class RealDebridEntry(SQLModel, table=True):
    """
    One row per TORRENT FOLDER in the Real-Debrid account.
    Granularity: torrent = version of a film (not individual files inside it).
    Parsed fields (parsed_*) are Ollama intermediate data, NOT canonical.
    """
    __tablename__ = "real_debrid_entry"
    __table_args__ = (
        UniqueConstraint("rd_torrent_id", name="uq_entry_rd_torrent_id"),
    )

    id:             Optional[int] = Field(default=None, primary_key=True)
    folder_name:    str           = Field(index=True)
    file_size:      int           = Field(default=0)
    rd_modified_at: str           = Field(default="")

    # RD API fields
    rd_torrent_id:  Optional[str] = Field(default=None, index=True)

    # Parsing layer — Ollama parses these from folder_name.
    # PARSED/INTERMEDIATE data. The UI never reads these directly.
    # Canonical data lives in movie (after TMDB confirms the match).
    parsed_title:      Optional[str]   = Field(default=None)
    parsed_year:       Optional[str]   = Field(default=None)
    is_movie:          Optional[bool]  = Field(default=None, index=True)
    edition:           Optional[str]   = Field(default=None)
    quality:           Optional[str]   = Field(default=None)
    codec:             Optional[str]   = Field(default=None)
    parse_confidence:  Optional[float] = Field(default=None)

    is_deleted:     bool          = Field(default=False, index=True)
    deleted_at:     Optional[datetime] = Field(default=None)
    last_seen_at:   Optional[datetime] = Field(default=None)
    sync_count:     int           = Field(default=0)
    created_at:     datetime      = Field(default_factory=_now)
    updated_at:     datetime      = Field(default_factory=_now)


# ── Layer 2: Canonical film entity ────────────────────────────────────────────

class Movie(SQLModel, table=True):
    """
    Canonical film entity. One row per unique film.
    tmdb_id is the authoritative deduplication key (UNIQUE, NULL until enriched).
    Absorbs all TMDB enrichment — no separate movie_metadata table needed.

    The 'best' version for streaming is movie_version WHERE priority=1.
    All versions are accessible via movie_version (ordered by priority 1, 2, 3...).
    """
    __tablename__ = "movie"
    __table_args__ = (
        UniqueConstraint("tmdb_id", name="uq_movie_tmdb_id"),
    )

    id:        Optional[int] = Field(default=None, primary_key=True)
    tmdb_id:   Optional[int] = Field(default=None, index=True)  # NULL until enriched; UNIQUE enforces dedup
    is_active: bool          = Field(
        sa_column=Column(Boolean, default=True, nullable=False, index=True)
    )

    # Parsed working data (from LLM parse of best entry's folder_name)
    parsed_title: str = Field(default="")

    # TMDB canonical fields — NULL until enriched
    title:               str            = Field(default="")
    year:                str            = Field(default="")
    poster:              str            = Field(default="")
    overview:            Optional[str]  = Field(default=None)
    director:            Optional[str]  = Field(default=None)
    runtime:             Optional[int]  = Field(
        sa_column=Column(Integer, nullable=True)
    )
    genres:              Optional[str]  = Field(default=None)   # JSON: '["Drama","Thriller"]'
    vote_average:        Optional[float]= Field(
        sa_column=Column(Float, nullable=True)
    )
    tagline:             Optional[str]  = Field(default=None)
    backdrop_url:        Optional[str]  = Field(default=None)
    fanart_thumb_url:    Optional[str]  = Field(default=None)  # Fanart.tv moviethumb (horizontal designed poster)
    youtube_trailer_key: Optional[str]  = Field(default=None)
    enriched_at:         Optional[datetime] = Field(default=None)

    created_at: datetime = Field(default_factory=_now)
    updated_at: datetime = Field(default_factory=_now)


class MovieVersion(SQLModel, table=True):
    """
    Junction: connects a Movie to every RealDebridEntry that is a version of that film.
    Each entry belongs to exactly one movie (entry_id UNIQUE).

    priority: 1=best for streaming, 2=second choice, NULL=unranked.
    Set by LLM ranking pass after all versions of a movie are known.
    Single-version movies default to priority=1 automatically.
    """
    __tablename__ = "movie_version"
    __table_args__ = (
        UniqueConstraint("entry_id", name="uq_movie_version_entry_id"),
    )

    id:       Optional[int] = Field(default=None, primary_key=True)
    movie_id: int = Field(
        sa_column=Column(
            Integer,
            ForeignKey("movie.id", ondelete="CASCADE"),
            nullable=False,
            index=True,
        )
    )
    entry_id: int = Field(
        sa_column=Column(
            Integer,
            ForeignKey("real_debrid_entry.id", ondelete="CASCADE"),
            nullable=False,
            index=True,
        )
    )
    priority: Optional[int] = Field(default=None)  # 1=best, 2=second, NULL=unranked
    created_at: datetime = Field(default_factory=_now)
    updated_at: datetime = Field(default_factory=_now)


# ── Sync history ──────────────────────────────────────────────────────────────

class SyncRun(SQLModel, table=True):
    __tablename__ = "sync_run"

    id:                 Optional[int]      = Field(default=None, primary_key=True)
    started_at:         datetime           = Field(default_factory=_now)
    finished_at:        Optional[datetime] = Field(default=None)
    structural_status:  str = Field(default="running", index=True)
    enrich_status:      str = Field(default="pending", index=True)
    entries_added:      int = Field(default=0)
    entries_updated:    int = Field(default=0)
    entries_deleted:    int = Field(default=0)
    movies_created:     int = Field(default=0)
    movies_updated:     int = Field(default=0)
    movies_deactivated: int = Field(default=0)
    parsed:             int = Field(default=0)
    enriched:           int = Field(default=0)
    enrich_failed:      int = Field(default=0)
    error:              Optional[str] = Field(default=None)
    created_at:         datetime = Field(default_factory=_now)
    updated_at:         datetime = Field(default_factory=_now)


# ── Auth ──────────────────────────────────────────────────────────────────────

class RDConnection(TimestampMixin, table=True):
    __tablename__ = "rd_connection"

    id:            Optional[int]       = Field(default=None, primary_key=True)
    client_id:     str                 = Field(nullable=False)
    client_secret: str                 = Field(nullable=False)
    access_token:  str                 = Field(nullable=False)
    refresh_token: str                 = Field(nullable=False)
    expires_at:    Optional[datetime]  = Field(default=None)
    rd_username:   Optional[str]       = Field(default=None)
    rd_email:      Optional[str]       = Field(default=None)
    rd_avatar:     Optional[str]       = Field(default=None)


# ── Response shapes ───────────────────────────────────────────────────────────

class MovieResponse(SQLModel):
    """Flat response — everything the UI needs, single query."""
    movie_id:            int
    is_active:           bool
    version_count:       int
    stream_url:          str
    file_size:           int
    rd_modified_at:      str
    folder_name:         str
    parsed_title:        str
    title:               str
    year:                str
    poster:              str
    tmdb_id:             Optional[int]
    overview:            Optional[str]
    director:            Optional[str]
    runtime:             Optional[int]
    genres:              list[str]
    vote_average:        Optional[float]
    tagline:             Optional[str]
    backdrop_url:        Optional[str]
    fanart_thumb_url:    Optional[str]
    youtube_trailer_key: Optional[str]


class SyncRunRead(SQLModel):
    id:                 int
    started_at:         datetime
    finished_at:        Optional[datetime]
    structural_status:  str
    enrich_status:      str
    entries_added:      int
    entries_updated:    int
    entries_deleted:    int
    movies_created:     int
    movies_updated:     int
    movies_deactivated: int
    parsed:             int
    enriched:           int
    enrich_failed:      int
    error:              Optional[str]
    created_at:         datetime


class TMDBDetailRead(SQLModel):
    """Response shape for /api/tmdb/{tmdb_id}."""
    tmdb_id:             int
    runtime:             Optional[int]
    genres:              list[str]
    vote_average:        Optional[float]
    tagline:             Optional[str]
    director:            Optional[str]
    backdrop_url:        Optional[str]
    fanart_thumb_url:    Optional[str]
    youtube_trailer_key: Optional[str]
    enriched_at:         Optional[datetime]


# Alias for frontend type generation compatibility
MovieRead = MovieResponse
