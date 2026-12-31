-- First-principles rename of accounts, inventory, and unified device-code authorizations.
ALTER TABLE service_connection RENAME TO linked_account;
ALTER INDEX service_connection_user_idx RENAME TO linked_account_user_idx;

ALTER TABLE debrid_connection RENAME TO inventory_sync;
ALTER TABLE inventory_sync RENAME COLUMN id TO account_id;

ALTER TABLE debrid_entry RENAME TO inventory_entry;
ALTER TABLE inventory_entry RENAME COLUMN connection_id TO account_id;
ALTER INDEX idx_debrid_entry_connection_epoch RENAME TO idx_inventory_entry_account_epoch;
ALTER INDEX debrid_entry_lower_hash_idx RENAME TO inventory_entry_lower_hash_idx;

-- Unified per-user device-code authorization scratchpad for all providers.
-- account_id is the idempotent completion receipt; encrypted state is wiped atomically on completion.
CREATE TABLE account_authorization (
    id UUID PRIMARY KEY DEFAULT uuidv7(),
    user_id UUID NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    provider service_provider NOT NULL,
    state BYTEA,
    expires_at TIMESTAMPTZ NOT NULL,
    poll_interval_seconds INTEGER NOT NULL CHECK (poll_interval_seconds > 0),
    next_poll_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_id UUID,
    lease_until TIMESTAMPTZ,
    account_id UUID REFERENCES linked_account(id) ON DELETE CASCADE,
    CHECK ((state IS NULL) = (account_id IS NOT NULL)),
    CHECK ((lease_id IS NULL) = (lease_until IS NULL)),
    CHECK (account_id IS NULL OR lease_id IS NULL)
);

CREATE INDEX account_authorization_expiry_idx ON account_authorization(expires_at);
CREATE INDEX account_authorization_user_idx ON account_authorization(user_id);
CREATE INDEX account_authorization_account_idx ON account_authorization(account_id);

DROP TABLE real_debrid_device_authorization;
DROP TABLE simkl_device_authorization;
