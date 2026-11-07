"""Move sync write permission onto connections; Temporal owns orchestration history.

Stop old Workflows/Workers before upgrade. The inventory and credentials are retained;
the obsolete SQL execution history is discarded. Downgrade recreates empty old tables.
"""

import sqlalchemy as sa
from alembic import op

revision = "0006_connection_sync"
down_revision = "0005_retire_legacy"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute("CREATE SEQUENCE sync_epoch_seq AS BIGINT INCREMENT 1 START 1 CACHE 1 NO CYCLE")
    op.add_column(
        "debrid_connection", sa.Column("sync_epoch", sa.BigInteger(), nullable=False, server_default="0")
    )
    op.add_column(
        "debrid_connection", sa.Column("scan_attempt", sa.Integer(), nullable=False, server_default="0")
    )
    op.add_column("debrid_connection", sa.Column("scan_id", sa.UUID(), nullable=True))
    op.add_column(
        "debrid_connection",
        sa.Column("writes_allowed", sa.Boolean(), nullable=False, server_default=sa.text("false")),
    )
    op.create_check_constraint("ck_debrid_connection_sync_epoch", "debrid_connection", "sync_epoch >= 0")
    op.create_check_constraint("ck_debrid_connection_scan_attempt", "debrid_connection", "scan_attempt >= 0")
    op.create_check_constraint(
        "ck_debrid_connection_scan_marker",
        "debrid_connection",
        "(scan_attempt = 0 AND scan_id IS NULL) OR (scan_attempt > 0 AND scan_id IS NOT NULL)",
    )
    op.drop_table("sync_job")
    op.drop_table("sync_run")


def downgrade() -> None:
    for name in (
        "ck_debrid_connection_scan_marker",
        "ck_debrid_connection_scan_attempt",
        "ck_debrid_connection_sync_epoch",
    ):
        op.drop_constraint(name, "debrid_connection", type_="check")
    for column in ("writes_allowed", "scan_id", "scan_attempt", "sync_epoch"):
        op.drop_column("debrid_connection", column)
    op.execute("DROP SEQUENCE sync_epoch_seq")
    op.execute(
        "\nCREATE TABLE sync_run (\n\tid UUID DEFAULT uuidv7() NOT NULL, \n\trequest_key TEXT NOT NULL, \n\tcreated_at TIMESTAMP WITH TIME ZONE DEFAULT now() NOT NULL, \n\tworkflow_started_at TIMESTAMP WITH TIME ZONE, \n\tclosed_at TIMESTAMP WITH TIME ZONE, \n\tPRIMARY KEY (id), \n\tCONSTRAINT uq_sync_run_request_key UNIQUE (request_key), \n\tCONSTRAINT ck_sync_run_request_key CHECK (octet_length(request_key) BETWEEN 1 AND 128 AND request_key !~ '[^!-~]')\n)\n"
    )
    op.execute("CREATE INDEX ix_sync_run_created ON sync_run (created_at)")
    op.execute(
        "CREATE INDEX ix_sync_run_undelivered ON sync_run (created_at) WHERE workflow_started_at IS NULL AND closed_at IS NULL"
    )
    op.execute(
        "\nCREATE TABLE sync_job (\n\tid UUID DEFAULT uuidv7() NOT NULL, \n\trun_id UUID NOT NULL, \n\tconnection_id UUID NOT NULL, \n\tgeneration UUID NOT NULL, \n\tscan_id UUID DEFAULT uuidv7() NOT NULL, \n\tactivity_attempt INTEGER DEFAULT 0 NOT NULL, \n\tobserved BIGINT DEFAULT 0 NOT NULL, \n\tinserted BIGINT DEFAULT 0 NOT NULL, \n\tdeleted BIGINT DEFAULT 0 NOT NULL, \n\tscan_completed_at TIMESTAMP WITH TIME ZONE, \n\tPRIMARY KEY (id), \n\tCONSTRAINT uq_sync_job_selection UNIQUE (run_id, connection_id), \n\tCONSTRAINT ck_sync_job_activity_attempt CHECK (activity_attempt >= 0), \n\tCONSTRAINT ck_sync_job_observed CHECK (observed >= 0), \n\tCONSTRAINT ck_sync_job_inserted CHECK (inserted >= 0), \n\tCONSTRAINT ck_sync_job_deleted CHECK (deleted >= 0), \n\tFOREIGN KEY(run_id) REFERENCES sync_run (id), \n\tFOREIGN KEY(connection_id) REFERENCES debrid_connection (id)\n)\n"
    )
    op.execute("CREATE INDEX ix_sync_job_connection ON sync_job (connection_id)")
    op.execute("CREATE INDEX ix_sync_job_run ON sync_job (run_id)")
