CREATE TABLE simkl_device_authorization (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    state BYTEA NOT NULL,
    interval_seconds INTEGER NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    next_poll_at TIMESTAMPTZ NOT NULL,
    lease_id UUID,
    lease_until TIMESTAMPTZ,
    connection_id UUID REFERENCES service_connection(id) ON DELETE CASCADE
);

CREATE INDEX simkl_device_authorization_expires_idx ON simkl_device_authorization(expires_at);

CREATE TABLE simkl_account_sync (
    simkl_account_id TEXT PRIMARY KEY CHECK (btrim(simkl_account_id) <> ''),
    last_activities_all TEXT,
    last_movies_plantowatch TEXT,
    last_checked_at TIMESTAMPTZ,
    last_reconciled_at TIMESTAMPTZ
);

CREATE TABLE simkl_watchlist_item (
    simkl_account_id TEXT NOT NULL CHECK (btrim(simkl_account_id) <> ''),
    simkl_id BIGINT NOT NULL CHECK (simkl_id > 0),
    slug TEXT,
    imdb_id TEXT,
    title TEXT NOT NULL CHECK (btrim(title) <> ''),
    year INTEGER,
    poster_path TEXT,
    added_at TIMESTAMPTZ,
    PRIMARY KEY (simkl_account_id, simkl_id)
);

CREATE INDEX simkl_watchlist_released_idx
    ON simkl_watchlist_item (simkl_account_id, year DESC NULLS LAST, added_at DESC NULLS LAST, simkl_id ASC);
CREATE INDEX simkl_watchlist_recent_idx
    ON simkl_watchlist_item (simkl_account_id, added_at DESC NULLS LAST, simkl_id ASC);
CREATE INDEX simkl_watchlist_title_idx
    ON simkl_watchlist_item (simkl_account_id, lower(title) ASC, simkl_id ASC);

CREATE TABLE simkl_movie_cache (
    simkl_id BIGINT PRIMARY KEY CHECK (simkl_id > 0),
    slug TEXT,
    imdb_id TEXT,
    fanart_path TEXT,
    logo_path TEXT,
    poster_path TEXT,
    youtube_trailer_key TEXT,
    rating DOUBLE PRECISION,
    runtime_minutes INTEGER,
    genres TEXT[] NOT NULL DEFAULT '{}',
    director TEXT,
    cached_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
