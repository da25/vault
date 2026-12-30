-- The last check may change without publishing new watch statuses.
ALTER TABLE watch_status_sync ADD COLUMN revision UUID NOT NULL DEFAULT uuidv7();
