"""Store the status reported by Real-Debrid."""

import sqlalchemy as sa
from alembic import op

revision = "0002_torrent_status"
down_revision = "0001_postgres"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("release", sa.Column("torrent_status", sa.String(), nullable=True))
    # The old flag identifies downloaded torrents but loses every other status.
    op.execute("UPDATE release SET torrent_status = 'downloaded' WHERE available IS TRUE")
    op.drop_index("ix_release_catalog", table_name="release")
    op.drop_column("release", "available")
    op.create_index(
        "ix_release_catalog",
        "release",
        ["account", "film_id"],
        postgresql_where=sa.text("present IS TRUE AND torrent_status = 'downloaded'"),
    )


def downgrade() -> None:
    op.add_column("release", sa.Column("available", sa.Boolean(), nullable=True))
    op.execute("UPDATE release SET available = present AND torrent_status IS NOT DISTINCT FROM 'downloaded'")
    op.alter_column("release", "available", nullable=False)
    op.create_check_constraint("release_check", "release", "NOT available OR present")
    op.drop_index("ix_release_catalog", table_name="release")
    op.drop_column("release", "torrent_status")
    op.create_index(
        "ix_release_catalog",
        "release",
        ["account", "film_id"],
        postgresql_where=sa.text("present IS TRUE AND available IS TRUE"),
    )
