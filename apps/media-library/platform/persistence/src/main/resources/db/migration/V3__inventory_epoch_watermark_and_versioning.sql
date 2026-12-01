ALTER TABLE debrid_connection
    ADD COLUMN completed_epoch BIGINT NOT NULL DEFAULT 0;

UPDATE debrid_connection
SET completed_epoch = scan_epoch
WHERE scan_completed = true;

ALTER TABLE debrid_entry
    ADD COLUMN last_seen_epoch BIGINT NOT NULL DEFAULT 0;

UPDATE debrid_entry e
SET last_seen_epoch = c.scan_epoch
FROM debrid_connection c
WHERE c.id = e.connection_id;

CREATE INDEX idx_debrid_entry_connection_epoch
    ON debrid_entry (connection_id, last_seen_epoch);

ALTER TABLE media
    ADD COLUMN metadata_version INTEGER NOT NULL DEFAULT 1;

ALTER TABLE entry_identification
    ADD COLUMN identification_version INTEGER NOT NULL DEFAULT 1;
