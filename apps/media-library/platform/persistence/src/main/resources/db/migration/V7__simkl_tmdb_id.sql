ALTER TABLE simkl_watchlist_item
    ADD COLUMN tmdb_id BIGINT CHECK (tmdb_id IS NULL OR tmdb_id > 0);

ALTER TABLE simkl_movie_cache
    ADD COLUMN tmdb_id BIGINT CHECK (tmdb_id IS NULL OR tmdb_id > 0);

CREATE INDEX simkl_watchlist_tmdb_idx
    ON simkl_watchlist_item (simkl_account_id, tmdb_id)
    WHERE tmdb_id IS NOT NULL;
