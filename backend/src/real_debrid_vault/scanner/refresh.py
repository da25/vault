"""
scanner/refresh.py — two distinct operations:

  run_sync(session)     — fast. rclone scan → upsert RealDebridEntry, soft-delete removed.
                          No TMDB, no title cleaning. Source of truth = Real-Debrid.

  run_extract(session)  — parallel TMDB lookups via asyncio.gather + Semaphore(5).
                          Only runs for entries without MediaMetadata yet (idempotent).
                          ~45s sequential → ~10s parallel.
"""
import asyncio
import json
import re
import subprocess
from collections import defaultdict
from datetime import datetime, timezone
from typing import Optional

import httpx
from rich.progress import BarColumn, Progress, SpinnerColumn, TaskProgressColumn, TextColumn
from sqlmodel import Session, col, select

from real_debrid_vault.config import get_settings
from real_debrid_vault.logging_config import get_logger
from real_debrid_vault.models import MediaMetadata, RealDebridEntry, SyncRun

logger   = get_logger(__name__)
settings = get_settings()

SKIP_KEYWORDS = [
    "formula 1", "rehearsal s01", "serial experiments", "neon genesis",
    "midnight gospel", "harry potter 8", "wizarding world", "harry potter 2001",
    "los ensayos", "main vaapas", "satluj", "m-asst", "狂野", "roast of kevin", "bolly4u",
]

_TECH_TAGS = re.compile(
    r"\s*(2160p|1080p|720p|UHD|BluRay|BDRip|WEB[-\s]?DL|WEBDL|HEVC|x265|x264|"
    r"H264|H265|AVC|HDR|DV|DTS|AAC|AC3|REMUX|HYBRID|REMASTERED|Criterion|"
    r"Collection|Bluray|10bit|HDR10|SURCODE|EPSiLON|Silence|Tigole|r00t|Bandi|"
    r"RARBG|YTS|BluBirD|PANAM|CiNEPHiLES|BLURANiUM|DreamHD|FraMeSToR|SARTRE|"
    r"HiFi|VXT|Grym|WeSLeY|nAV1gator|DDR|Ghost).*",
    re.IGNORECASE,
)


# ── Title helpers (extraction layer only) ─────────────────────────────────────

def clean_display(folder: str) -> str:
    t = re.sub(r"\.(mkv|mp4)$", "", folder, flags=re.IGNORECASE)
    t = re.sub(r"[._]", " ", t)
    t = _TECH_TAGS.sub("", t)
    t = re.sub(r"\s*\[.*", "", t)
    t = re.sub(r"\s*\+.*", "", t)
    return re.sub(r"\s+", " ", t).strip()


def normalize_title(folder: str) -> str:
    t = clean_display(folder)
    t = re.sub(r"\s*(19|20)\d\d.*", "", t)
    t = re.sub(r"\s*\(.*", "", t)
    return re.sub(r"\s+", " ", t).strip().lower()


def stream_score(file_size: int, folder: str) -> float:
    """Lower score = better streaming version. Used to pick is_primary."""
    gb = file_size / 1_073_741_824
    f  = folder.lower()
    if gb > 25:
        return 1000 + gb
    if "remux" in f and gb > 15:
        return 500 + gb
    if ("x265" in f or "hevc" in f) and 3 < gb < 16:
        return -gb
    return gb


# ── TMDB — async, parallel ────────────────────────────────────────────────────

async def _search_tmdb_one(
    client: httpx.AsyncClient,
    api_key: str,
    display: str,
    semaphore: asyncio.Semaphore,
) -> dict:
    """Single async TMDB lookup, rate-limited by semaphore."""
    m     = re.search(r"\b(19|20)\d\d\b", display)
    year  = m.group(0) if m else None
    query = display[: m.start()].strip() if m else display
    params: dict = {"api_key": api_key, "query": query}
    if year:
        params["year"] = year
    async with semaphore:
        try:
            r       = await client.get(
                "https://api.themoviedb.org/3/search/movie",
                params=params,
                timeout=8,
            )
            results = r.json().get("results", [])
            if results:
                hit = results[0]
                return {
                    "title":    hit["title"],
                    "year":     hit.get("release_date", "")[:4],
                    "poster":   f"{settings.tmdb_poster_base}{hit['poster_path']}" if hit.get("poster_path") else "",
                    "tmdb_id":  hit["id"],
                    "overview": hit.get("overview") or "",
                }
        except Exception as exc:
            logger.error("tmdb.lookup_error", display=display, error=str(exc), exc_info=True)
    return {}


async def _fetch_all_tmdb(
    entries: list[RealDebridEntry],
    api_key: str,
    progress: Progress,
    task_id: int,
) -> list[dict]:
    """Fan out all TMDB lookups concurrently, max 5 in-flight at once."""
    semaphore = asyncio.Semaphore(5)

    async def fetch_one(entry: RealDebridEntry) -> dict:
        display = clean_display(entry.folder_name)
        result  = await _search_tmdb_one(client, api_key, display, semaphore)
        progress.update(task_id, advance=1, description=f"[dim]{display[:45]}[/]")
        return result

    async with httpx.AsyncClient() as client:
        return await asyncio.gather(*[fetch_one(e) for e in entries])


# ── Sync — only touches RealDebridEntry ───────────────────────────────────────

def run_sync(session: Session) -> SyncRun:
    """
    Scan the rclone remote and mirror its state into RealDebridEntry.
    No title cleaning, no TMDB. Fast (~5s after initial scan).
    """
    now      = datetime.now(timezone.utc)
    sync_run = SyncRun(started_at=now)
    session.add(sync_run)
    session.commit()
    session.refresh(sync_run)

    try:
        logger.info("sync.started", sync_run_id=sync_run.id, sync_run=sync_run.model_dump())
        result = subprocess.run(
            ["rclone", "lsjson", "--recursive", settings.rclone_remote],
            capture_output=True, text=True,
        )
        if result.returncode != 0:
            raise RuntimeError(f"rclone exited {result.returncode}: {result.stderr.strip()}")

        raw_entries = json.loads(result.stdout)
        video_files = [
            e for e in raw_entries
            if not e["IsDir"]
            and e["Path"].startswith("torrents/")
            and re.search(r"\.(mkv|mp4)$", e["Name"], re.IGNORECASE)
        ]
        logger.info("sync.rclone_scan", total_entries=len(raw_entries), video_files=len(video_files))

        # Build lookup of current file_paths
        current: dict[str, dict] = {}
        for v in video_files:
            current[v["Path"]] = {
                "folder_name":    v["Path"].split("/")[1],
                "file_name":      v["Name"],
                "file_path":      v["Path"],
                "file_size":      v["Size"],
                "stream_url":     f"{settings.stream_base_url}/{v['Path']}",
                "rd_modified_at": v["ModTime"][:19].replace("T", " "),
            }

        # Load all existing entries keyed by file_path
        existing = {e.file_path: e for e in session.exec(select(RealDebridEntry)).all()}
        logger.debug("sync.db_state", existing_entries=len(existing), current_entries=len(current))

        stats = {"added": 0, "updated": 0, "restored": 0, "soft_deleted": 0}

        for file_path, data in current.items():
            if file_path in existing:
                entry = existing[file_path]
                if entry.is_deleted:
                    entry.is_deleted  = False
                    entry.deleted_at  = None
                    stats["restored"] += 1
                    logger.info("sync.entry_restored", entry=entry.model_dump())
                else:
                    stats["updated"] += 1
                entry.file_size      = data["file_size"]
                entry.rd_modified_at = data["rd_modified_at"]
                entry.last_seen_at   = now
                entry.updated_at     = now
                entry.sync_count    += 1
                session.add(entry)
            else:
                new_entry = RealDebridEntry(**data, last_seen_at=now, sync_count=1)
                session.add(new_entry)
                stats["added"] += 1
                logger.info("sync.entry_added", entry_data=data)

        # Soft-delete anything no longer in the remote
        for file_path, entry in existing.items():
            if file_path not in current and not entry.is_deleted:
                entry.is_deleted = True
                entry.deleted_at = now
                entry.updated_at = now
                session.add(entry)
                stats["soft_deleted"] += 1
                logger.info("sync.entry_soft_deleted", entry=entry.model_dump())

        session.commit()

        total_active = len(session.exec(
            select(RealDebridEntry).where(RealDebridEntry.is_deleted == False)  # noqa: E712
        ).all())

        sync_run.finished_at  = datetime.now(timezone.utc)
        sync_run.status       = "completed"
        sync_run.added        = stats["added"]
        sync_run.updated      = stats["updated"]
        sync_run.restored     = stats["restored"]
        sync_run.soft_deleted = stats["soft_deleted"]
        sync_run.total_active = total_active
        session.add(sync_run)
        session.commit()
        session.refresh(sync_run)

        logger.info("sync.completed", sync_run=sync_run.model_dump(), stats=stats)

    except Exception as exc:
        sync_run.finished_at = datetime.now(timezone.utc)
        sync_run.status      = "failed"
        sync_run.error       = str(exc)
        session.add(sync_run)
        session.commit()
        logger.error("sync.failed", sync_run=sync_run.model_dump(), error=str(exc), exc_info=True)
        raise

    return sync_run


# ── Extract — only touches MediaMetadata ──────────────────────────────────────

def run_extract(session: Session) -> dict:
    """
    For every active RealDebridEntry without MediaMetadata:
      1. Fan out all TMDB lookups in parallel (asyncio.gather + Semaphore(5)).
      2. Upsert MediaMetadata for each result.
      3. Recompute is_primary flags across all tmdb_id groups.

    ~45 s sequential → ~10 s parallel. Idempotent.
    """
    api_key = settings.tmdb_api_key
    if not api_key:
        raise RuntimeError("TMDB_API_KEY not set in .env")

    existing_meta_entry_ids = {
        m.entry_id for m in session.exec(select(MediaMetadata)).all()
    }
    candidates = session.exec(
        select(RealDebridEntry).where(
            RealDebridEntry.is_deleted == False,  # noqa: E712
            col(RealDebridEntry.id).not_in(existing_meta_entry_ids) if existing_meta_entry_ids
            else RealDebridEntry.id != None,  # noqa: E711
        )
    ).all()

    to_extract = [
        e for e in candidates
        if not any(k in normalize_title(e.folder_name) for k in SKIP_KEYWORDS)
    ]
    stats = {"extracted": 0, "tmdb_miss": 0, "skipped": len(candidates) - len(to_extract)}

    if not to_extract:
        logger.info("extract.nothing_new", existing_metadata=len(existing_meta_entry_ids))
        return stats

    logger.info("extract.started", count=len(to_extract), skipped=stats["skipped"],
                entry_ids=[e.id for e in to_extract])

    with Progress(
        SpinnerColumn(),
        TextColumn("[progress.description]{task.description}"),
        BarColumn(), TaskProgressColumn(),
        transient=False,
    ) as progress:
        task_id = progress.add_task("TMDB…", total=len(to_extract))
        tmdb_results: list[dict] = asyncio.run(
            _fetch_all_tmdb(to_extract, api_key, progress, task_id)
        )

    for entry, tmdb in zip(to_extract, tmdb_results):
        display = clean_display(entry.folder_name)
        meta = MediaMetadata(
            entry_id      = entry.id,
            display_title = display,
            title         = tmdb.get("title") or display,
            year          = tmdb.get("year", ""),
            poster        = tmdb.get("poster", ""),
            tmdb_id       = tmdb.get("tmdb_id"),
            overview      = tmdb.get("overview") or None,
        )
        session.add(meta)
        if tmdb:
            stats["extracted"] += 1
            logger.info("extract.metadata_created",
                        entry=entry.model_dump(), tmdb_result=tmdb, metadata=meta.model_dump())
        else:
            stats["tmdb_miss"] += 1
            logger.warning("extract.tmdb_miss",
                           entry=entry.model_dump(), display_title=display)

    session.commit()
    _update_primary_flags(session)

    session.commit()
    _update_primary_flags(session)
    logger.info("extract.completed", stats=stats)
    return stats


def _update_primary_flags(session: Session) -> None:
    """
    For each tmdb_id group, set is_primary=True on the entry with the best
    stream_score, False on all others. Runs after extract.
    """
    all_meta = session.exec(select(MediaMetadata)).all()

    # Group by tmdb_id (use id as fallback for no-TMDB entries)
    by_tmdb: dict[Optional[int], list[MediaMetadata]] = defaultdict(list)
    for m in all_meta:
        key = m.tmdb_id if m.tmdb_id else -m.id  # negative id = unique bucket for no-tmdb
        by_tmdb[key].append(m)

    for group in by_tmdb.values():
        if len(group) == 1:
            group[0].is_primary = True
            session.add(group[0])
            continue
        # Pick best by stream_score (needs entry file_size + folder_name)
        entry_map = {
            e.id: e
            for e in session.exec(
                select(RealDebridEntry).where(
                    col(RealDebridEntry.id).in_([m.entry_id for m in group])
                )
            ).all()
        }
        best = min(
            group,
            key=lambda m: stream_score(
                entry_map[m.entry_id].file_size,
                entry_map[m.entry_id].folder_name,
            ),
        )
        for m in group:
            m.is_primary = m.id == best.id
            session.add(m)

    session.commit()
