-- An attempt is either pending with encrypted state or completed with a user receipt.
ALTER TABLE debrid_login
    ADD CONSTRAINT debrid_login_state_check CHECK ((state IS NULL) = (user_id IS NOT NULL)),
    ADD CONSTRAINT debrid_login_lease_check CHECK ((lease_id IS NULL) = (lease_until IS NULL)),
    ADD CONSTRAINT debrid_login_completed_lease_check CHECK (user_id IS NULL OR lease_id IS NULL);
