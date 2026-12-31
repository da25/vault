-- A normalized patch per source. The consolidated media row remains the read model.
ALTER TABLE media_metadata_sync
    ADD COLUMN metadata JSONB NOT NULL DEFAULT '{}'::jsonb
    CHECK (jsonb_typeof(metadata) = 'object');

-- Previously resolved values have no reliable field provenance. Retain them as
-- the lowest-priority fallback until providers supply the individual fields.
INSERT INTO media_metadata_sync (media_id, source, schema_version, metadata)
SELECT id, 'legacy', 0, jsonb_strip_nulls(jsonb_build_object(
    'title', NULLIF(title, 'Untitled'), 'year', year, 'releasedDate', released_date,
    'runtimeMinutes', runtime_minutes, 'genres', genres, 'director', director,
    'overview', overview, 'originalLanguage', original_language, 'country', country,
    'certification', certification, 'backdropUrl', backdrop_url, 'posterUrl', poster_url,
    'logoUrl', logo_url, 'youtubeTrailerKey', youtube_trailer_key
))
FROM media;
