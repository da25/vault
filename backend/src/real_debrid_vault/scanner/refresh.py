"""
scanner/refresh.py — unified sync pipeline.

Pipeline stages:
  run_full_sync(session)   — structural sync: RD API scan → real_debrid_entry + movie/movie_version
  run_parse_pass(session)  — LLM parsing: folder_name → parsed fields on real_debrid_entry
  run_enrich(session)      — TMDB canonicalization: parsed title → tmdb_id → Movie fields

Data flow:
  folder_name (unstructured)
    → [Ollama] → parsed_title, is_movie, edition, quality, codec   (PARSED, intermediate)
    → [TMDB]   → movie.tmdb_id, title, poster, ...                 (CANONICAL, structured)

Movie deduplication:
  movie.tmdb_id UNIQUE is the canonical guard.
  If two entries resolve to the same tmdb_id, they share one Movie row
  via movie_version — no duplicates ever created.
"""
import asyncio
from collections import defaultdict
from datetime import datetime, timezone
from typing import Optional

import httpx
from rich.progress import BarColumn, Progress, SpinnerColumn, TaskProgressColumn, TextColumn
from sqlalchemy import func
from sqlmodel import Session, select

from real_debrid_vault.config import get_settings
from real_debrid_vault.logging_config import get_logger
from real_debrid_vault.models import Movie, MovieVersion, RealDebridEntry, SyncRun

logger   = get_logger(__name__)
settings = get_settings()


# ── TMDB helper ───────────────────────────────────────────────────────────────

async def _enrich_tmdb_one(
    client: httpx.AsyncClient,
    api_key: str,
    title: str,
    year: Optional[str],
    semaphore: asyncio.Semaphore,
) -> dict:
    """Search TMDB for a title, then fetch full detail + Fanart.tv in parallel."""
    params: dict = {"api_key": api_key, "query": title}
    if year:
        params["year"] = year
    async with semaphore:
        try:
            r = await client.get(
                "https://api.themoviedb.org/3/search/movie",
                params=params, timeout=8,
            )
            results = r.json().get("results", [])
            if not results:
                return {}
            hit = results[0]
            tmdb_id = hit["id"]

            # Fetch detail (includes genres, runtime, tagline, vote_average, backdrop)
            # and videos (YouTube trailer key) in one call via append_to_response
            detail_r, fanart_r = await asyncio.gather(
                client.get(
                    f"https://api.themoviedb.org/3/movie/{tmdb_id}",
                    params={"api_key": api_key, "append_to_response": "videos,credits"},
                    timeout=10,
                ),
                client.get(
                    f"https://webservice.fanart.tv/v3/movies/{tmdb_id}",
                    params={"api_key": settings.fanart_api_key},
                    timeout=8,
                ) if settings.fanart_api_key else asyncio.sleep(0),
                return_exceptions=True,
            )

            detail = detail_r.json() if not isinstance(detail_r, Exception) else {}

            # Director from credits
            director = None
            crew = detail.get("credits", {}).get("crew", [])
            for c in crew:
                if c.get("job") == "Director":
                    director = c.get("name")
                    break

            # YouTube trailer key
            trailer_key = None
            for v in detail.get("videos", {}).get("results", []):
                if v.get("site") == "YouTube" and v.get("type") == "Trailer":
                    trailer_key = v.get("key")
                    break
            if not trailer_key:
                for v in detail.get("videos", {}).get("results", []):
                    if v.get("site") == "YouTube":
                        trailer_key = v.get("key")
                        break

            # Fanart moviethumb (horizontal landscape thumbnail)
            fanart_thumb = None
            if not isinstance(fanart_r, Exception) and hasattr(fanart_r, "json"):
                try:
                    fthumbs = fanart_r.json().get("moviethumb", [])
                    if fthumbs:
                        fanart_thumb = fthumbs[0].get("url")
                except Exception:
                    pass

            backdrop = None
            if detail.get("backdrop_path"):
                backdrop = f"{settings.tmdb_backdrop_base}{detail['backdrop_path']}"

            genres_list = [g["name"] for g in detail.get("genres", [])]

            return {
                "tmdb_id":             tmdb_id,
                "title":               detail.get("title") or hit.get("title", ""),
                "year":                (detail.get("release_date") or hit.get("release_date", ""))[:4],
                "poster":              f"{settings.tmdb_poster_base}{hit['poster_path']}" if hit.get("poster_path") else "",
                "overview":            detail.get("overview") or hit.get("overview") or "",
                "backdrop_url":        backdrop,
                "fanart_thumb_url":    fanart_thumb,
                "youtube_trailer_key": trailer_key,
                "runtime":             detail.get("runtime"),
                "director":            director,
                "genres":              ", ".join(genres_list) if genres_list else None,
                "vote_average":        detail.get("vote_average"),
                "tagline":             detail.get("tagline") or None,
            }
        except Exception as exc:
            logger.error("tmdb.lookup_error", title=title, error=str(exc))
    return {}


# ── Parse pass ────────────────────────────────────────────────────────────────

async def run_parse_pass(session: Session) -> dict:
    """
    LLM parsing pass: for every active real_debrid_entry without parsed_title,
    run the LLM parser and store PARSED fields (intermediate, not canonical).
    Idempotent. Called between Phase 2 and Phase 3 in run_full_sync.
    """
    from real_debrid_vault.scanner.title_extractor import parse_folder_names_parallel

    to_parse = session.exec(
        select(RealDebridEntry).where(
            RealDebridEntry.is_deleted == False,    # noqa: E712
            RealDebridEntry.parsed_title == None,   # noqa: E711
        )
    ).all()

    if not to_parse:
        logger.info("parse_pass.nothing_new")
        return {"parsed": 0, "failed": 0, "non_movies": 0}

    logger.info("parse_pass.started", count=len(to_parse))

    with Progress(SpinnerColumn(), TextColumn("{task.description}"), BarColumn(), TaskProgressColumn(),
                  transient=True) as progress:
        task_id = progress.add_task("Parsing folder names…", total=len(to_parse))
        results = await parse_folder_names_parallel(
            [e.folder_name for e in to_parse], progress, task_id
        )

    stats = {"parsed": 0, "failed": 0, "non_movies": 0}
    now = datetime.now(timezone.utc)
    for entry, result in zip(to_parse, results):
        if isinstance(result, Exception):
            stats["failed"] += 1
            logger.warning("parse_pass.entry_failed", folder=entry.folder_name, error=str(result))
            continue
        entry.parsed_title     = result.title
        entry.parsed_year      = result.year
        entry.is_movie         = result.is_movie
        entry.edition          = result.edition
        entry.quality          = result.quality
        entry.codec            = result.codec
        entry.parse_confidence = result.confidence
        entry.updated_at       = now
        session.add(entry)
        if result.is_movie:
            stats["parsed"] += 1
        else:
            stats["non_movies"] += 1

    session.commit()
    logger.info("parse_pass.completed", stats=stats)
    return stats


# ── Main sync ─────────────────────────────────────────────────────────────────

def run_full_sync(session: Session) -> SyncRun:
    """
    Single transactional sync.

    Phase 1: RD API scan + DB prefetch (concurrent)
    Phase 2: upsert real_debrid_entry, soft-delete missing  [commit]
    [LLM parse pass — outside transaction]
    Phase 3: create/update movie + movie_version
             uses tmdb_id (from Movie) or parsed_title+year for grouping
             priority=1 auto-set for first/only version
    Phase 4: deactivate movies with no active versions
    Phase 5: SyncRun commit

    Phase 6 (run_enrich) runs post-commit as background task.
    """
    from real_debrid_vault.api.auth import get_active_token
    token = get_active_token(session)

    if not token:
        raise RuntimeError(
            "No Real-Debrid connection. Connect first via POST /api/auth/rd/connect."
        )

    now      = datetime.now(timezone.utc)
    sync_run = SyncRun(structural_status="running", enrich_status="pending", started_at=now)
    session.add(sync_run)
    session.commit()
    session.refresh(sync_run)

    try:
        # ── Phase 1: RD API scan + DB prefetch — CONCURRENT ──────────────────
        import concurrent.futures
        from real_debrid_vault.scanner.rd_api import scan_library

        def _scan_rd_api() -> list[dict]:
            logger.info("full_sync.phase1.rd_api_start")
            return [t.to_dict() for t in asyncio.run(scan_library(token))]

        def _load_db_state() -> tuple[dict, dict, dict]:
            existing_entries = {e.rd_torrent_id: e
                                for e in session.exec(select(RealDebridEntry)).all()
                                if e.rd_torrent_id}
            existing_mvs     = {mv.entry_id: mv for mv in session.exec(select(MovieVersion)).all()}
            existing_movies  = {m.id: m for m in session.exec(select(Movie)).all()}
            return existing_entries, existing_mvs, existing_movies

        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            scan_f = pool.submit(_scan_rd_api)
            db_f   = pool.submit(_load_db_state)
            torrents                                              = scan_f.result()
            existing_entries, existing_mvs, existing_movies      = db_f.result()

        logger.info("full_sync.phase1.done",
                    torrents=len(torrents), existing_entries=len(existing_entries))

        # ── Phase 2: upsert real_debrid_entry ────────────────────────────────
        current: dict[str, dict] = {t["rd_torrent_id"]: t for t in torrents}
        e_stats = {"added": 0, "updated": 0, "deleted": 0}

        for rd_torrent_id, data in current.items():
            if rd_torrent_id in existing_entries:
                entry = existing_entries[rd_torrent_id]
                if entry.is_deleted:
                    entry.is_deleted = False
                    entry.deleted_at = None
                entry.file_size      = data["file_size"]
                entry.rd_modified_at = data["rd_modified_at"]
                entry.folder_name    = data["folder_name"]
                entry.last_seen_at   = now
                entry.updated_at     = now
                entry.sync_count    += 1
                session.add(entry)
                e_stats["updated"] += 1
            else:
                new_entry = RealDebridEntry(
                    folder_name    = data["folder_name"],
                    rd_torrent_id  = rd_torrent_id,
                    file_size      = data["file_size"],
                    rd_modified_at = data["rd_modified_at"],
                    last_seen_at   = now,
                    sync_count     = 1,
                )
                session.add(new_entry)
                session.flush()
                existing_entries[rd_torrent_id] = new_entry
                e_stats["added"] += 1

        for rd_torrent_id, entry in existing_entries.items():
            if rd_torrent_id not in current and not entry.is_deleted:
                entry.is_deleted = True
                entry.deleted_at = now
                entry.updated_at = now
                session.add(entry)
                e_stats["deleted"] += 1

        session.flush()
        logger.info("full_sync.phase2.done", **e_stats)

        # ── LLM parse pass (between Phase 2 and 3) ────────────────────────────
        parse_stats = asyncio.run(run_parse_pass(session))

        # ── Phase 3: sync movie + movie_version ───────────────────────────────
        tmdb_to_movie: dict[int, Movie] = {
            m.tmdb_id: m for m in existing_movies.values() if m.tmdb_id
        }

        norm_to_movie: dict[str, Movie] = {}
        for entry_id, mv in existing_mvs.items():
            entry_obj = next((e for e in existing_entries.values() if e.id == entry_id), None)
            if entry_obj:
                key = _entry_norm_key(entry_obj)
                if mv.movie_id in existing_movies:
                    norm_to_movie[key] = existing_movies[mv.movie_id]

        m_stats = {"created": 0, "updated": 0}
        active_entries = [e for e in existing_entries.values() if not e.is_deleted]

        for entry in active_entries:
            if entry.id in existing_mvs:
                m_stats["updated"] += 1
                continue

            if entry.is_movie is False:
                continue

            movie: Movie | None = None
            if entry.parsed_title:
                norm_key = _entry_norm_key(entry)
                movie = norm_to_movie.get(norm_key)

            if movie is None:
                movie = Movie(
                    is_active    = True,
                    parsed_title = entry.parsed_title or entry.folder_name,
                    title        = entry.parsed_title or "",
                    year         = entry.parsed_year or "",
                )
                session.add(movie)
                session.flush()
                norm_key = _entry_norm_key(entry)
                norm_to_movie[norm_key] = movie
                m_stats["created"] += 1

            existing_version_count = session.exec(
                select(func.count(MovieVersion.id)).where(MovieVersion.movie_id == movie.id)
            ).one()
            priority = 1 if existing_version_count == 0 else None

            mv = MovieVersion(movie_id=movie.id, entry_id=entry.id, priority=priority)
            session.add(mv)
            existing_mvs[entry.id] = mv

        session.flush()
        logger.info("full_sync.phase3.done", **m_stats)

        # ── Phase 4: deactivate movies with no active versions ────────────────
        deactivated = 0
        all_movies_fresh = session.exec(select(Movie)).all()
        entry_by_id = {e.id: e for e in existing_entries.values()}
        mv_by_movie: dict[int, list[MovieVersion]] = defaultdict(list)
        for mv in session.exec(select(MovieVersion)).all():
            mv_by_movie[mv.movie_id].append(mv)

        for movie in all_movies_fresh:
            versions = mv_by_movie.get(movie.id, [])
            active = [v for v in versions
                      if not entry_by_id.get(v.entry_id, RealDebridEntry(is_deleted=True)).is_deleted]
            if not active and movie.is_active:
                movie.is_active  = False
                movie.updated_at = now
                session.add(movie)
                deactivated += 1

        logger.info("full_sync.phase4.done", deactivated=deactivated)

        # ── Phase 5: finalize SyncRun ─────────────────────────────────────────
        sync_run.finished_at        = datetime.now(timezone.utc)
        sync_run.structural_status  = "completed"
        sync_run.entries_added      = e_stats["added"]
        sync_run.entries_updated    = e_stats["updated"]
        sync_run.entries_deleted    = e_stats["deleted"]
        sync_run.movies_created     = m_stats["created"]
        sync_run.movies_updated     = m_stats["updated"]
        sync_run.movies_deactivated = deactivated
        sync_run.parsed             = parse_stats.get("parsed", 0)
        sync_run.updated_at         = datetime.now(timezone.utc)
        session.add(sync_run)
        session.commit()
        session.refresh(sync_run)

        logger.info("full_sync.structural.complete",
                    sync_run_id=sync_run.id, entries=e_stats, movies=m_stats,
                    parse_stats=parse_stats)

    except Exception as exc:
        sync_run.finished_at       = datetime.now(timezone.utc)
        sync_run.structural_status = "failed"
        sync_run.error             = str(exc)
        sync_run.updated_at        = datetime.now(timezone.utc)
        session.add(sync_run)
        session.commit()
        logger.error("full_sync.structural.failed",
                     sync_run_id=sync_run.id, error=str(exc), exc_info=True)
        raise

    return sync_run


def _entry_norm_key(entry: RealDebridEntry) -> str:
    if entry.parsed_title:
        return f"{entry.parsed_title.lower().strip()}|{entry.parsed_year or ''}"
    return f"{entry.folder_name.lower().strip()}|"


def run_enrich(session: Session, sync_run_id: Optional[int] = None) -> dict:
    """
    Phase 6 — TMDB canonicalization. Writes to Movie directly.
    For each active Movie without tmdb_id:
      → get best entry → use parsed_title+year → TMDB search → tmdb_id
      → if tmdb_id already belongs to another Movie: merge (move versions, deactivate duplicate)
      → else: update Movie fields with TMDB data

    Runs post-commit (never holds SQLite open during HTTP calls).
    """
    api_key = settings.tmdb_api_key
    if not api_key:
        raise RuntimeError("TMDB_API_KEY not set")

    sync_run = session.get(SyncRun, sync_run_id) if sync_run_id else None
    if sync_run:
        sync_run.enrich_status = "running"
        sync_run.updated_at    = datetime.now(timezone.utc)
        session.add(sync_run)
        session.commit()

    movies_to_enrich = session.exec(
        select(Movie).where(Movie.is_active == True, Movie.tmdb_id == None)  # noqa: E712,E711
    ).all()
    logger.info("enrich.started", count=len(movies_to_enrich))

    stats = {"enriched": 0, "failed": 0, "merged": 0}
    if not movies_to_enrich:
        _finalize_enrich(session, sync_run, stats)
        return stats

    entries_for_enrichment: list[tuple[Movie, RealDebridEntry]] = []
    for movie in movies_to_enrich:
        best_mv = session.exec(
            select(MovieVersion)
            .where(MovieVersion.movie_id == movie.id, MovieVersion.priority == 1)
        ).first()
        if not best_mv:
            any_mv = session.exec(
                select(MovieVersion).where(MovieVersion.movie_id == movie.id)
            ).first()
            best_mv = any_mv
        if best_mv:
            entry = session.get(RealDebridEntry, best_mv.entry_id)
            if entry:
                entries_for_enrichment.append((movie, entry))

    async def _pipeline_one(
        movie: Movie,
        entry: RealDebridEntry,
        tmdb_sem: asyncio.Semaphore,
        client: httpx.AsyncClient,
    ) -> tuple[Movie, RealDebridEntry, dict]:
        if not entry.parsed_title:
            return movie, entry, {}
        if entry.is_movie is False:
            return movie, entry, {}
        tmdb = await _enrich_tmdb_one(client, api_key, entry.parsed_title, entry.parsed_year, tmdb_sem)
        return movie, entry, tmdb

    async def _run_pipeline() -> list:
        tmdb_sem = asyncio.Semaphore(5)
        async with httpx.AsyncClient() as client:
            return await asyncio.gather(*[
                _pipeline_one(m, e, tmdb_sem, client)
                for m, e in entries_for_enrichment
            ])

    pipeline_results = asyncio.run(_run_pipeline())
    tmdb_id_seen: dict[int, Movie] = {}

    for movie, entry, tmdb in pipeline_results:
        tmdb_id = tmdb.get("tmdb_id")

        if not tmdb_id:
            movie.parsed_title = entry.parsed_title or entry.folder_name
            movie.title        = movie.parsed_title
            movie.year         = entry.parsed_year or ""
            movie.updated_at   = datetime.now(timezone.utc)
            session.add(movie)
            stats["failed"] += 1
            logger.warning("enrich.tmdb_miss", movie_id=movie.id, folder=entry.folder_name)
            continue

        existing = session.exec(select(Movie).where(Movie.tmdb_id == tmdb_id)).first()
        if existing and existing.id != movie.id:
            logger.info("enrich.merge", keep=existing.id, drop=movie.id, tmdb_id=tmdb_id)
            for mv in session.exec(select(MovieVersion).where(MovieVersion.movie_id == movie.id)).all():
                already = session.exec(
                    select(MovieVersion)
                    .where(MovieVersion.movie_id == existing.id, MovieVersion.entry_id == mv.entry_id)
                ).first()
                if not already:
                    mv.movie_id   = existing.id
                    mv.priority   = None
                    mv.updated_at = datetime.now(timezone.utc)
                    session.add(mv)
                else:
                    session.delete(mv)
            movie.is_active  = False
            movie.updated_at = datetime.now(timezone.utc)
            session.add(movie)
            session.flush()
            stats["merged"] += 1
            continue

        if tmdb_id in tmdb_id_seen:
            canonical = tmdb_id_seen[tmdb_id]
            logger.info("enrich.batch_merge", keep=canonical.id, drop=movie.id)
            for mv in session.exec(select(MovieVersion).where(MovieVersion.movie_id == movie.id)).all():
                already = session.exec(
                    select(MovieVersion)
                    .where(MovieVersion.movie_id == canonical.id, MovieVersion.entry_id == mv.entry_id)
                ).first()
                if not already:
                    mv.movie_id   = canonical.id
                    mv.priority   = None
                    mv.updated_at = datetime.now(timezone.utc)
                    session.add(mv)
                else:
                    session.delete(mv)
            movie.is_active  = False
            movie.updated_at = datetime.now(timezone.utc)
            session.add(movie)
            session.flush()
            stats["merged"] += 1
            continue

        movie.tmdb_id             = tmdb_id
        movie.parsed_title        = entry.parsed_title or entry.folder_name
        movie.title               = tmdb.get("title") or movie.parsed_title
        movie.year                = tmdb.get("year", "") or entry.parsed_year or ""
        movie.poster              = tmdb.get("poster", "")
        movie.overview            = tmdb.get("overview")
        movie.backdrop_url        = tmdb.get("backdrop_url")
        movie.fanart_thumb_url    = tmdb.get("fanart_thumb_url")
        movie.youtube_trailer_key = tmdb.get("youtube_trailer_key")
        movie.runtime             = tmdb.get("runtime")
        movie.director            = tmdb.get("director")
        movie.genres              = tmdb.get("genres")
        movie.vote_average        = tmdb.get("vote_average")
        movie.tagline             = tmdb.get("tagline")
        movie.enriched_at         = datetime.now(timezone.utc)
        movie.updated_at          = datetime.now(timezone.utc)
        session.add(movie)
        tmdb_id_seen[tmdb_id] = movie
        stats["enriched"] += 1
        logger.info("enrich.movie_enriched",
                    movie_id=movie.id, title=movie.title, tmdb_id=tmdb_id)

    session.commit()
    _finalize_enrich(session, sync_run, stats)
    return stats


def _finalize_enrich(session: Session, sync_run: Optional[SyncRun], stats: dict) -> None:
    logger.info("enrich.complete", **stats)
    if sync_run:
        sync_run.enrich_status = "completed"
        sync_run.enriched      = stats["enriched"]
        sync_run.enrich_failed = stats["failed"]
        sync_run.updated_at    = datetime.now(timezone.utc)
        session.add(sync_run)
        session.commit()
