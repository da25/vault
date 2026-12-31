-- One writable attempt per account. Only the holder of the locked inventory_sync
-- row can stage, replace or publish its pages.
CREATE TABLE inventory_scan_item (
    account_id UUID NOT NULL REFERENCES inventory_sync(account_id) ON DELETE CASCADE,
    source_id TEXT NOT NULL CHECK (btrim(source_id) <> ''),
    name TEXT NOT NULL CHECK (btrim(name) <> ''),
    hash TEXT NOT NULL CHECK (btrim(hash) <> ''),
    size_bytes BIGINT NOT NULL CHECK (size_bytes >= 0),
    added_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    PRIMARY KEY (account_id, source_id)
);

-- Duplicate detection now uses the staging key. Only completed scans update entries.
ALTER TABLE inventory_entry DROP COLUMN last_seen_scan_id;
