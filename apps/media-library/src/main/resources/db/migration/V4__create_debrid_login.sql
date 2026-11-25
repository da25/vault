CREATE TABLE debrid_connection (
    id UUID PRIMARY KEY DEFAULT uuidv7(),
    user_id UUID NOT NULL UNIQUE REFERENCES app_user(id) ON DELETE CASCADE,
    account_id BIGINT NOT NULL UNIQUE CHECK (account_id > 0),
    credentials BYTEA NOT NULL
);

-- Browser sessions hold only this row's ID, never the device code or tokens.
CREATE TABLE debrid_login (
    id UUID PRIMARY KEY DEFAULT uuidv7(),
    state BYTEA,
    expires_at TIMESTAMPTZ NOT NULL,
    poll_interval INTEGER NOT NULL CHECK (poll_interval > 0),
    next_poll_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_id UUID,
    lease_until TIMESTAMPTZ,
    user_id UUID REFERENCES app_user(id) ON DELETE CASCADE
);
CREATE INDEX debrid_login_expiry_idx ON debrid_login(expires_at);
