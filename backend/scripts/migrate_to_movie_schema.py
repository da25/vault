#!/usr/bin/env python3
"""
scripts/migrate_to_movie_schema.py

One-shot migration: populate Movie, MovieVersion, MovieMetadata from
existing media_metadata rows (the old schema).

Run once:
    cd backend && uv run python scripts/migrate_to_movie_schema.py

Safe to re-run — skips entries already assigned to a MovieVersion.
"""
import json
import sys
from pathlib import Path

# Make the package importable from scripts/
sys.path.insert(0, str(Path(__file__).parent.parent / "src"))

import structlog
from sqlmodel import Session, select

from real_debrid_vault.database import engine
from real_debrid_vault.models import (
    MediaMetadata,
    Movie,
    MovieMetadata,
    MovieVersion,
    RealDebridEntry,
)
from real_debrid_vault.scanner.refresh import stream_score

log = structlog.get_logger("migrate_to_movie_schema")


def run() -> None:
    with Session(engine) as session:
        # Index existing MovieVersion assignments so we can skip already-migrated entries
        existing_mv_entry_ids: set[int] = {
            mv.entry_id for mv in session.exec(select(MovieVersion)).all()
        }
        existing_movie_by_tmdb: dict[int, Movie] = {
            mv.entry_id: session.get(Movie, mv.movie_id)  # type: ignore[arg-type]
            for mv in session.exec(select(MovieVersion)).all()
            if session.get(Movie, mv.movie_id) and session.get(Movie, mv.movie_id).is_active  # type: ignore[union-attr]
        }

        # Build tmdb_id → existing Movie map from already-migrated rows
        tmdb_to_movie: dict[int, Movie] = {}
        for movie_id_val in {mv.movie_id for mv in session.exec(select(MovieVersion)).all()}:
            m = session.get(Movie, movie_id_val)
            mm = session.exec(select(MovieMetadata).where(MovieMetadata.movie_id == movie_id_val)).first()
            if m and mm and mm.tmdb_id:
                tmdb_to_movie[mm.tmdb_id] = m

        # Load all old media_metadata rows with their entries
        old_rows = session.exec(select(MediaMetadata)).all()
        entries_by_id: dict[int, RealDebridEntry] = {
            e.id: e for e in session.exec(select(RealDebridEntry)).all()
        }

        stats = {"movies_created": 0, "versions_created": 0, "metadata_created": 0, "skipped": 0}

        for old_meta in old_rows:
            entry = entries_by_id.get(old_meta.entry_id)
            if not entry:
                log.warning("migrate.entry_missing", entry_id=old_meta.entry_id)
                continue

            if old_meta.entry_id in existing_mv_entry_ids:
                stats["skipped"] += 1
                continue

            score = stream_score(entry.file_size, entry.folder_name)

            # Find or create Movie — match by tmdb_id if possible
            movie: Movie | None = None
            if old_meta.tmdb_id and old_meta.tmdb_id in tmdb_to_movie:
                movie = tmdb_to_movie[old_meta.tmdb_id]
            else:
                movie = Movie(best_entry_id=entry.id, is_active=not entry.is_deleted)
                session.add(movie)
                session.flush()  # get movie.id
                if old_meta.tmdb_id:
                    tmdb_to_movie[old_meta.tmdb_id] = movie
                stats["movies_created"] += 1

            # MovieVersion
            mv = MovieVersion(movie_id=movie.id, entry_id=entry.id, stream_score=score)
            session.add(mv)
            existing_mv_entry_ids.add(entry.id)
            stats["versions_created"] += 1

            # MovieMetadata — only if Movie doesn't have one yet
            has_meta = session.exec(
                select(MovieMetadata).where(MovieMetadata.movie_id == movie.id)
            ).first()
            if not has_meta and old_meta.is_primary:
                # Try to get rich data from tmdb_cache
                from real_debrid_vault.models import TMDBCache
                cache = session.get(TMDBCache, old_meta.tmdb_id) if old_meta.tmdb_id else None
                mm = MovieMetadata(
                    movie_id      = movie.id,
                    display_title = old_meta.display_title or old_meta.title,
                    title         = old_meta.title or old_meta.display_title,
                    year          = old_meta.year,
                    poster        = old_meta.poster,
                    tmdb_id       = old_meta.tmdb_id,
                    overview      = old_meta.overview,
                    director      = cache.director if cache else None,
                    runtime       = cache.runtime if cache else None,
                    genres        = cache.genres if cache else None,
                    vote_average  = cache.vote_average if cache else None,
                    tagline       = cache.tagline if cache else None,
                    backdrop_url  = cache.backdrop_url if cache else None,
                    extracted_at  = old_meta.extracted_at,
                )
                session.add(mm)
                stats["metadata_created"] += 1

        # Recompute best_entry_id for every Movie
        all_movies = session.exec(select(Movie)).all()
        for movie in all_movies:
            versions = session.exec(
                select(MovieVersion).where(MovieVersion.movie_id == movie.id)
            ).all()
            active_versions = [
                v for v in versions
                if not entries_by_id.get(v.entry_id, RealDebridEntry(is_deleted=True)).is_deleted
            ]
            if not active_versions:
                movie.is_active = False
            else:
                best = min(active_versions, key=lambda v: v.stream_score)
                movie.best_entry_id = best.entry_id
                movie.is_active = True
            session.add(movie)

        session.commit()

        log.info("migrate.complete", **stats)
        print(f"\nMigration complete: {stats}")


if __name__ == "__main__":
    run()
