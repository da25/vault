ALTER TABLE debrid_connection
    ADD COLUMN refresh_lease_id UUID,
    ADD COLUMN refresh_lease_until TIMESTAMPTZ,
    ADD CONSTRAINT debrid_connection_refresh_lease_check
        CHECK ((refresh_lease_id IS NULL) = (refresh_lease_until IS NULL));
