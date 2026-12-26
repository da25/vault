-- Normalize canonical media catalog (media, media_external_id, media_metadata_sync)
-- and provider-agnostic watch status tables (watch_status_sync, watch_status).

ALTER TABLE media
    ADD COLUMN released_date DATE,
    ADD COLUMN runtime_minutes INTEGER CHECK (runtime_minutes IS NULL OR runtime_minutes > 0),
    ADD COLUMN director TEXT,
    ADD COLUMN genres TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN overview TEXT,
    ADD COLUMN original_language TEXT,
    ADD COLUMN country TEXT,
    ADD COLUMN certification TEXT,
    ADD COLUMN poster_url TEXT,
    ADD COLUMN logo_url TEXT;

CREATE TABLE media_external_id (
    media_id UUID NOT NULL REFERENCES media(id) ON DELETE CASCADE,
    source TEXT NOT NULL CHECK (btrim(source) <> ''),
    external_id TEXT NOT NULL CHECK (btrim(external_id) <> ''),
    slug TEXT,
    PRIMARY KEY (media_id, source),
    UNIQUE (source, external_id)
);

CREATE TABLE media_metadata_sync (
    media_id UUID NOT NULL REFERENCES media(id) ON DELETE CASCADE,
    source TEXT NOT NULL CHECK (btrim(source) <> ''),
    schema_version INTEGER NOT NULL DEFAULT 1 CHECK (schema_version >= 0),
    synced_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (media_id, source)
);

CREATE INDEX media_metadata_sync_source_version_idx
    ON media_metadata_sync (source, schema_version, media_id);

-- 1. Backfill existing media rows into media_external_id & media_metadata_sync.
INSERT INTO media_external_id (media_id, source, external_id)
SELECT id, 'tmdb', tmdb_id::TEXT
FROM media
WHERE tmdb_id IS NOT NULL
ON CONFLICT DO NOTHING;

INSERT INTO media_external_id (media_id, source, external_id)
SELECT id, 'imdb', btrim(imdb_id)
FROM media
WHERE imdb_id IS NOT NULL AND btrim(imdb_id) <> ''
ON CONFLICT DO NOTHING;

INSERT INTO media_metadata_sync (media_id, source, schema_version, synced_at)
SELECT id, 'tmdb', metadata_version, CURRENT_TIMESTAMP
FROM media
WHERE tmdb_id IS NOT NULL
ON CONFLICT DO NOTHING;

-- Drop legacy provider-specific columns before inserting new Simkl-only media rows
-- (media.tmdb_id is NOT NULL prior to this drop).
ALTER TABLE media
    DROP COLUMN tmdb_id,
    DROP COLUMN imdb_id,
    DROP COLUMN metadata_version;

-- 2. Backfill simkl_watchlist_item + simkl_movie_cache into canonical media.
-- First, link any Simkl movies that match an existing media row via tmdb_id or imdb_id.
WITH simkl_union AS (
    SELECT
        COALESCE(c.simkl_id, w.simkl_id) AS simkl_id,
        COALESCE(c.slug, w.slug) AS slug,
        COALESCE(c.tmdb_id, w.tmdb_id) AS tmdb_id,
        COALESCE(c.imdb_id, w.imdb_id) AS imdb_id,
        COALESCE(w.title, 'Simkl #' || c.simkl_id::TEXT) AS title,
        w.year AS year,
        c.fanart_path,
        c.logo_path,
        COALESCE(c.poster_path, w.poster_path) AS poster_path,
        c.youtube_trailer_key,
        c.runtime_minutes,
        COALESCE(c.genres, '{}'::TEXT[]) AS genres,
        c.director,
        c.cached_at
    FROM simkl_movie_cache c
    FULL OUTER JOIN (
        SELECT DISTINCT ON (simkl_id)
            simkl_id, slug, tmdb_id, imdb_id, title, year, poster_path
        FROM simkl_watchlist_item
        ORDER BY simkl_id, added_at DESC NULLS LAST
    ) w ON w.simkl_id = c.simkl_id
),
matched AS (
    SELECT
        s.*,
        COALESCE(
            (SELECT e.media_id FROM media_external_id e WHERE e.source = 'tmdb' AND e.external_id = s.tmdb_id::TEXT),
            (SELECT e.media_id FROM media_external_id e WHERE e.source = 'imdb' AND e.external_id = btrim(s.imdb_id))
        ) AS existing_media_id
    FROM simkl_union s
)
INSERT INTO media_external_id (media_id, source, external_id, slug)
SELECT existing_media_id, 'simkl', simkl_id::TEXT, slug
FROM matched
WHERE existing_media_id IS NOT NULL
ON CONFLICT DO NOTHING;

-- Enrich matched existing media rows with Simkl fields (never clobbering TMDB title/backdrop/trailer).
UPDATE media m
SET
    runtime_minutes = COALESCE(m.runtime_minutes, CASE WHEN c.runtime_minutes > 0 THEN c.runtime_minutes END),
    director = COALESCE(m.director, c.director),
    genres = CASE WHEN cardinality(m.genres) = 0 THEN c.genres ELSE m.genres END,
    backdrop_url = COALESCE(
        m.backdrop_url,
        CASE WHEN c.fanart_path IS NOT NULL AND btrim(c.fanart_path) <> ''
            THEN 'https://simkl.in/fanart/' || c.fanart_path || '_mobile.webp' END
    ),
    poster_url = COALESCE(
        m.poster_url,
        CASE WHEN c.poster_path IS NOT NULL AND btrim(c.poster_path) <> ''
            THEN 'https://simkl.in/posters/' || c.poster_path || '_w.webp' END
    ),
    logo_url = COALESCE(
        m.logo_url,
        CASE WHEN c.logo_path IS NOT NULL AND btrim(c.logo_path) <> ''
            THEN 'https://simkl.in/logos/' || c.logo_path || '_w.avif' END
    ),
    youtube_trailer_key = COALESCE(m.youtube_trailer_key, c.youtube_trailer_key)
FROM media_external_id e
JOIN simkl_movie_cache c ON e.source = 'simkl' AND e.external_id = c.simkl_id::TEXT
WHERE m.id = e.media_id;

-- Insert new canonical media rows for Simkl movies not yet present in media.
DO $$
DECLARE
    rec RECORD;
    new_media_id UUID;
BEGIN
    FOR rec IN
        SELECT
            COALESCE(c.simkl_id, w.simkl_id) AS simkl_id,
            COALESCE(c.slug, w.slug) AS slug,
            COALESCE(c.tmdb_id, w.tmdb_id) AS tmdb_id,
            COALESCE(c.imdb_id, w.imdb_id) AS imdb_id,
            COALESCE(w.title, 'Simkl #' || c.simkl_id::TEXT) AS title,
            w.year AS year,
            c.fanart_path,
            c.logo_path,
            COALESCE(c.poster_path, w.poster_path) AS poster_path,
            c.youtube_trailer_key,
            c.runtime_minutes,
            COALESCE(c.genres, '{}'::TEXT[]) AS genres,
            c.director,
            c.cached_at
        FROM simkl_movie_cache c
        FULL OUTER JOIN (
            SELECT DISTINCT ON (simkl_id)
                simkl_id, slug, tmdb_id, imdb_id, title, year, poster_path
            FROM simkl_watchlist_item
            ORDER BY simkl_id, added_at DESC NULLS LAST
        ) w ON w.simkl_id = c.simkl_id
        WHERE NOT EXISTS (
            SELECT 1 FROM media_external_id e
            WHERE e.source = 'simkl' AND e.external_id = COALESCE(c.simkl_id, w.simkl_id)::TEXT
        )
    LOOP
        INSERT INTO media (
            type, title, year, runtime_minutes, director, genres,
            backdrop_url, poster_url, logo_url, youtube_trailer_key
        ) VALUES (
            'movie',
            rec.title,
            rec.year,
            CASE WHEN rec.runtime_minutes > 0 THEN rec.runtime_minutes END,
            rec.director,
            rec.genres,
            CASE WHEN rec.fanart_path IS NOT NULL AND btrim(rec.fanart_path) <> ''
                THEN 'https://simkl.in/fanart/' || rec.fanart_path || '_mobile.webp' END,
            CASE WHEN rec.poster_path IS NOT NULL AND btrim(rec.poster_path) <> ''
                THEN 'https://simkl.in/posters/' || rec.poster_path || '_w.webp' END,
            CASE WHEN rec.logo_path IS NOT NULL AND btrim(rec.logo_path) <> ''
                THEN 'https://simkl.in/logos/' || rec.logo_path || '_w.avif' END,
            rec.youtube_trailer_key
        )
        RETURNING id INTO new_media_id;

        INSERT INTO media_external_id (media_id, source, external_id, slug)
        VALUES (new_media_id, 'simkl', rec.simkl_id::TEXT, rec.slug)
        ON CONFLICT DO NOTHING;

        IF rec.tmdb_id IS NOT NULL THEN
            INSERT INTO media_external_id (media_id, source, external_id)
            VALUES (new_media_id, 'tmdb', rec.tmdb_id::TEXT)
            ON CONFLICT DO NOTHING;
        END IF;

        IF rec.imdb_id IS NOT NULL AND btrim(rec.imdb_id) <> '' THEN
            INSERT INTO media_external_id (media_id, source, external_id)
            VALUES (new_media_id, 'imdb', btrim(rec.imdb_id))
            ON CONFLICT DO NOTHING;
        END IF;
    END LOOP;
END $$;

INSERT INTO media_metadata_sync (media_id, source, schema_version, synced_at)
SELECT e.media_id, 'simkl', 0, c.cached_at
FROM media_external_id e
JOIN simkl_movie_cache c ON e.source = 'simkl' AND e.external_id = c.simkl_id::TEXT
ON CONFLICT DO NOTHING;

-- 3. Drop legacy simkl_movie_cache table.
DROP TABLE simkl_movie_cache;

-- 4. Create provider-agnostic watch_status_sync and watch_status tables.
CREATE TABLE watch_status_sync (
    account_id UUID PRIMARY KEY REFERENCES linked_account(id) ON DELETE CASCADE,
    remote_cursor TEXT,
    movies_cursor TEXT,
    last_checked_at TIMESTAMPTZ,
    last_reconciled_at TIMESTAMPTZ
);

CREATE TABLE watch_status (
    account_id UUID NOT NULL REFERENCES linked_account(id) ON DELETE CASCADE,
    media_id UUID NOT NULL REFERENCES media(id),
    status TEXT NOT NULL CHECK (status IN ('plan_to_watch', 'watched', 'dropped')),
    added_at TIMESTAMPTZ,
    watched_at TIMESTAMPTZ,
    PRIMARY KEY (account_id, media_id)
);

CREATE INDEX watch_status_account_status_added_idx
    ON watch_status (account_id, status, added_at DESC NULLS LAST, media_id ASC);
CREATE INDEX watch_status_media_idx
    ON watch_status (media_id, status);

-- Backfill watch_status_sync (reset last_reconciled_at = NULL so next sync pulls all statuses).
INSERT INTO watch_status_sync (account_id, remote_cursor, movies_cursor, last_checked_at, last_reconciled_at)
SELECT la.id, s.last_activities_all, NULL, s.last_checked_at, NULL
FROM simkl_account_sync s
JOIN linked_account la ON la.provider = 'simkl' AND la.external_account_id = s.simkl_account_id
ON CONFLICT DO NOTHING;

-- Backfill watch_status from simkl_watchlist_item.
INSERT INTO watch_status (account_id, media_id, status, added_at, watched_at)
SELECT la.id, e.media_id, 'plan_to_watch', w.added_at, NULL
FROM simkl_watchlist_item w
JOIN linked_account la ON la.provider = 'simkl' AND la.external_account_id = w.simkl_account_id
JOIN media_external_id e ON e.source = 'simkl' AND e.external_id = w.simkl_id::TEXT
ON CONFLICT DO NOTHING;

DROP TABLE simkl_watchlist_item;
DROP TABLE simkl_account_sync;
