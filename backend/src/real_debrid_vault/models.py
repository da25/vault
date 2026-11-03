"""
models.py — SQLModel table definitions.

Two-layer design:
  RealDebridEntry  → raw mirror of the rclone remote. Only structural data
                     that comes directly from rclone lsjson. No interpretation.
  MediaMetadata    → enriched data derived from RealDebridEntry (title cleaning
                     + TMDB lookup). Populated by the extract step, not sync.
  SyncRun          → history of every rclone sync operation.
"""
from datetime import datetime, timezone
from typing import Optional

from sqlmodel import Field, SQLModel


def _now() -> datetime:
    return datetime.now(timezone.utc)


class TimestampMixin(SQLModel):
    created_at: datetime = Field(default_factory=_now)
    updated_at: datetime = Field(default_factory=_now)


# ── Raw Real-Debrid mirror ─────────────────────────────────────────────────────

class RealDebridEntry(TimestampMixin, table=True):
    """
    One row per video file visible in the rclone remote.
    Columns map 1-to-1 to what rclone lsjson returns — no cleaning,
    no interpretation, no external lookups.
    If Real-Debrid changes its folder structure, only this table is affected.
    """
    __tablename__ = "real_debrid_entry"

    id:             Optional[int] = Field(default=None, primary_key=True)
    folder_name:    str           = Field(index=True)    # top-level torrent folder (raw)
    file_name:      str                                   # video filename inside the folder
    file_path:      str           = Field(unique=True)   # full path, e.g. torrents/Folder/file.mkv
    file_size:      int           = Field(default=0)     # bytes, as returned by rclone
    stream_url:     str           = Field(unique=True)   # http://localhost:8765/{file_path}
    rd_modified_at: str           = Field(default="")    # rclone ModTime ISO string

    # Soft delete — set when the path disappears from a rclone scan
    is_deleted:     bool               = Field(default=False, index=True)
    deleted_at:     Optional[datetime] = Field(default=None)

    # Sync bookkeeping
    last_seen_at:   Optional[datetime] = Field(default=None)
    sync_count:     int                = Field(default=0)


# ── Extracted / enriched metadata ─────────────────────────────────────────────

class MediaMetadata(TimestampMixin, table=True):
    """
    Enriched metadata for a RealDebridEntry, populated by the extract step.
    One row per entry (1-to-1). Created only after title cleaning + TMDB lookup.

    is_primary marks the recommended stream version when multiple entries
    resolve to the same TMDB movie (e.g. four versions of Obsession).
    """
    __tablename__ = "media_metadata"

    id:           Optional[int] = Field(default=None, primary_key=True)
    entry_id:     int           = Field(foreign_key="real_debrid_entry.id", unique=True, index=True)

    # Derived from folder_name by title-cleaning heuristics
    display_title: str = Field(default="", index=True)   # cleaned folder name before TMDB

    # From TMDB (may be empty if lookup failed)
    title:        str           = Field(default="")
    year:         str           = Field(default="")
    poster:       str           = Field(default="")      # https://image.tmdb.org/t/p/w500/...
    tmdb_id:      Optional[int] = Field(default=None, index=True)
    overview:     Optional[str] = Field(default=None)

    # When multiple entries share the same tmdb_id, is_primary=True marks the
    # best streaming version (chosen by stream_score heuristic in extract step).
    is_primary:   bool     = Field(default=False, index=True)

    extracted_at: datetime = Field(default_factory=_now)


# ── Sync history ───────────────────────────────────────────────────────────────

class SyncRun(TimestampMixin, table=True):
    """One row per rclone sync operation."""
    __tablename__ = "sync_run"

    id:           Optional[int]      = Field(default=None, primary_key=True)
    started_at:   datetime           = Field(default_factory=_now)
    finished_at:  Optional[datetime] = Field(default=None)
    status:       str                = Field(default="running", index=True)  # running|completed|failed
    added:        int                = Field(default=0)
    updated:      int                = Field(default=0)
    restored:     int                = Field(default=0)
    soft_deleted: int                = Field(default=0)
    total_active: int                = Field(default=0)
    error:        Optional[str]      = Field(default=None)


# ── Response shapes (no table=True) ───────────────────────────────────────────

class EntryRead(SQLModel):
    id:             int
    folder_name:    str
    file_name:      str
    file_path:      str
    file_size:      int
    stream_url:     str
    rd_modified_at: str
    is_deleted:     bool
    deleted_at:     Optional[datetime]
    last_seen_at:   Optional[datetime]
    sync_count:     int
    created_at:     datetime
    updated_at:     datetime


class MovieRead(SQLModel):
    """Joined view: entry + metadata — what the UI consumes."""
    entry_id:       int
    folder_name:    str
    stream_url:     str
    rd_modified_at: str
    file_size:      int
    display_title:  str
    title:          str
    year:           str
    poster:         str
    tmdb_id:        Optional[int]
    overview:       Optional[str]
    is_primary:     bool
    is_deleted:     bool


class SyncRunRead(SQLModel):
    id:           int
    started_at:   datetime
    finished_at:  Optional[datetime]
    status:       str
    added:        int
    updated:      int
    restored:     int
    soft_deleted: int
    total_active: int
    error:        Optional[str]
    created_at:   datetime
