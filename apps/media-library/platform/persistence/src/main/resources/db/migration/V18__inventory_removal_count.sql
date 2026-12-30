ALTER TABLE inventory_sync
    ADD COLUMN removed_count BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT inventory_removal_count_valid
        CHECK (removed_count >= 0 AND (scan_completed OR removed_count = 0));
