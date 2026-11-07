"""Remove manual decisions; store entry resolution with the accepted association.

Stop old Workers before applying this migration. Connection credentials, source entries,
media identities, associations, and linked-entry resolutions are retained. Downgrade
recreates automatic processing rows; deleted manual decisions are not recovered.
"""

import sqlalchemy as sa
from alembic import op

revision = "0007_automatic_media"
down_revision = "0006_connection_sync"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("entry_media", sa.Column("video_resolution", sa.Text(), nullable=True))
    op.execute("""
        UPDATE entry_media AS association
        SET video_resolution = processing.video_resolution
        FROM entry_processing AS processing
        WHERE processing.entry_id = association.entry_id
    """)
    op.drop_table("entry_processing")
    op.execute("DROP TYPE processing_disposition")


def downgrade() -> None:
    op.execute("CREATE TYPE processing_disposition AS ENUM ('automatic', 'excluded')")
    op.execute("""
        CREATE TABLE entry_processing (
            entry_id UUID PRIMARY KEY REFERENCES debrid_entry(id) ON DELETE CASCADE,
            video_resolution TEXT,
            disposition processing_disposition NOT NULL DEFAULT 'automatic',
            revision BIGINT NOT NULL DEFAULT 0,
            CONSTRAINT ck_entry_processing_revision CHECK (revision >= 0)
        )
    """)
    op.execute("""
        INSERT INTO entry_processing (entry_id, video_resolution)
        SELECT entry_id, video_resolution FROM entry_media
    """)
    op.drop_column("entry_media", "video_resolution")
