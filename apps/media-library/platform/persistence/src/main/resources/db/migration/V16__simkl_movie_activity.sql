-- Preserve watch history. Old aggregate cursors cannot tell which status buckets changed.
ALTER TABLE watch_status_sync
    ADD COLUMN planned_cursor text,
    ADD COLUMN completed_cursor text,
    ADD COLUMN dropped_cursor text,
    ADD COLUMN removed_cursor text;

UPDATE watch_status_sync SET last_reconciled_at = NULL, last_checked_at = NULL;
