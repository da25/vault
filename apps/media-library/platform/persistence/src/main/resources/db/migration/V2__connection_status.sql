ALTER TABLE service_connection
    ADD COLUMN reauthorization_required BOOLEAN NOT NULL DEFAULT false;

ALTER TABLE debrid_connection
    ADD COLUMN last_synced_at TIMESTAMPTZ;
