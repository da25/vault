"""Add normalized inventory and Temporal acceptance/write-safety records.

The legacy tables remain during the tested repository/Worker staging step.
They are removed at application cutover; this revision does not copy library data.
"""

from alembic import op

revision = "0004_temporal_inventory"
down_revision = "0003_page_sync"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute("CREATE TYPE debrid_provider AS ENUM ('real_debrid')")
    op.execute("CREATE TYPE entry_status AS ENUM ('downloaded')")
    op.execute("CREATE TYPE processing_disposition AS ENUM ('automatic', 'excluded')")
    op.execute("CREATE TYPE media_type AS ENUM ('movie')")
    op.execute("""
CREATE TABLE debrid_connection (
	id UUID DEFAULT uuidv7() NOT NULL,
	provider debrid_provider NOT NULL,
	account_id TEXT NOT NULL,
	username TEXT,
	generation UUID DEFAULT uuidv7() NOT NULL,
	credentials JSONB,
	expires_at TIMESTAMP WITH TIME ZONE,
	PRIMARY KEY (id),
	CONSTRAINT uq_debrid_connection_account UNIQUE (provider, account_id)
)
""")
    op.execute("""
CREATE TABLE media (
	id UUID DEFAULT uuidv7() NOT NULL,
	type media_type NOT NULL,
	tmdb_id INTEGER NOT NULL,
	imdb_id TEXT,
	title TEXT NOT NULL,
	year INTEGER,
	artwork_url TEXT,
	youtube_trailer_key TEXT,
	PRIMARY KEY (id),
	CONSTRAINT uq_media_tmdb UNIQUE (type, tmdb_id),
	CONSTRAINT ck_media_tmdb_id CHECK (tmdb_id > 0)
)
""")
    op.execute("""
CREATE TABLE sync_run (
	id UUID DEFAULT uuidv7() NOT NULL,
	request_key TEXT NOT NULL,
	created_at TIMESTAMP WITH TIME ZONE DEFAULT now() NOT NULL,
	workflow_started_at TIMESTAMP WITH TIME ZONE,
	closed_at TIMESTAMP WITH TIME ZONE,
	PRIMARY KEY (id),
	CONSTRAINT uq_sync_run_request_key UNIQUE (request_key),
	CONSTRAINT ck_sync_run_request_key CHECK (octet_length(request_key) BETWEEN 1 AND 128 AND request_key !~ '[^!-~]')
)
""")
    op.execute("CREATE INDEX ix_sync_run_created ON sync_run (created_at)")
    op.execute(
        "CREATE INDEX ix_sync_run_undelivered ON sync_run (created_at) WHERE workflow_started_at IS NULL AND closed_at IS NULL"
    )
    op.execute("""
CREATE TABLE debrid_entry (
	id UUID DEFAULT uuidv7() NOT NULL,
	connection_id UUID NOT NULL,
	source_id TEXT NOT NULL,
	name TEXT NOT NULL,
	hash TEXT,
	size_bytes BIGINT NOT NULL,
	status entry_status NOT NULL,
	added_at TIMESTAMP WITH TIME ZONE,
	completed_at TIMESTAMP WITH TIME ZONE,
	last_seen_scan_id UUID NOT NULL,
	PRIMARY KEY (id),
	CONSTRAINT uq_debrid_entry_source UNIQUE (connection_id, source_id),
	CONSTRAINT ck_debrid_entry_size CHECK (size_bytes >= 0),
	FOREIGN KEY(connection_id) REFERENCES debrid_connection (id)
)
""")
    op.execute("CREATE INDEX ix_debrid_entry_scan ON debrid_entry (connection_id, last_seen_scan_id)")
    op.execute("""
CREATE TABLE sync_job (
	id UUID DEFAULT uuidv7() NOT NULL,
	run_id UUID NOT NULL,
	connection_id UUID NOT NULL,
	generation UUID NOT NULL,
	scan_id UUID DEFAULT uuidv7() NOT NULL,
	activity_attempt INTEGER DEFAULT 0 NOT NULL,
	observed BIGINT DEFAULT 0 NOT NULL,
	inserted BIGINT DEFAULT 0 NOT NULL,
	deleted BIGINT DEFAULT 0 NOT NULL,
	scan_completed_at TIMESTAMP WITH TIME ZONE,
	PRIMARY KEY (id),
	CONSTRAINT uq_sync_job_selection UNIQUE (run_id, connection_id),
	CONSTRAINT ck_sync_job_activity_attempt CHECK (activity_attempt >= 0),
	CONSTRAINT ck_sync_job_observed CHECK (observed >= 0),
	CONSTRAINT ck_sync_job_inserted CHECK (inserted >= 0),
	CONSTRAINT ck_sync_job_deleted CHECK (deleted >= 0),
	FOREIGN KEY(run_id) REFERENCES sync_run (id),
	FOREIGN KEY(connection_id) REFERENCES debrid_connection (id)
)
""")
    op.execute("CREATE INDEX ix_sync_job_connection ON sync_job (connection_id)")
    op.execute("CREATE INDEX ix_sync_job_run ON sync_job (run_id)")
    op.execute("""
CREATE TABLE entry_media (
	entry_id UUID NOT NULL,
	media_id UUID NOT NULL,
	PRIMARY KEY (entry_id),
	FOREIGN KEY(entry_id) REFERENCES debrid_entry (id) ON DELETE CASCADE,
	FOREIGN KEY(media_id) REFERENCES media (id)
)
""")
    op.execute("CREATE INDEX ix_entry_media_media ON entry_media (media_id)")
    op.execute("""
CREATE TABLE entry_processing (
	entry_id UUID NOT NULL,
	video_resolution TEXT,
	disposition processing_disposition DEFAULT 'automatic' NOT NULL,
	revision BIGINT DEFAULT 0 NOT NULL,
	PRIMARY KEY (entry_id),
	CONSTRAINT ck_entry_processing_revision CHECK (revision >= 0),
	FOREIGN KEY(entry_id) REFERENCES debrid_entry (id) ON DELETE CASCADE
)
""")


def downgrade() -> None:
    op.drop_table("entry_processing")
    op.drop_table("entry_media")
    op.drop_table("sync_job")
    op.drop_table("debrid_entry")
    op.drop_table("sync_run")
    op.drop_table("media")
    op.drop_table("debrid_connection")
    op.execute("DROP TYPE media_type")
    op.execute("DROP TYPE processing_disposition")
    op.execute("DROP TYPE entry_status")
    op.execute("DROP TYPE debrid_provider")
