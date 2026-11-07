"""Track page checkpoints and delete missing torrents after a complete scan."""

import sqlalchemy as sa
from alembic import op

revision = "0003_page_sync"
down_revision = "0002_torrent_status"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("release", sa.Column("last_seen_sync_id", sa.BigInteger(), nullable=True))
    op.execute("DELETE FROM release WHERE present IS FALSE")
    op.drop_index("ix_release_catalog", table_name="release")
    op.drop_column("release", "present")
    op.create_index(
        "ix_release_catalog",
        "release",
        ["account", "film_id"],
        postgresql_where=sa.text("torrent_status = 'downloaded'"),
    )


def downgrade() -> None:
    op.add_column("release", sa.Column("present", sa.Boolean(), nullable=False, server_default=sa.true()))
    op.alter_column("release", "present", server_default=None)
    op.drop_index("ix_release_catalog", table_name="release")
    op.drop_column("release", "last_seen_sync_id")
    op.create_index(
        "ix_release_catalog",
        "release",
        ["account", "film_id"],
        postgresql_where=sa.text("present IS TRUE AND torrent_status = 'downloaded'"),
    )
