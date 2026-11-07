"""Create the PostgreSQL vault schema."""

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision = "0001_postgres"
down_revision = None
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public")
    op.create_table(
        "connection",
        sa.Column("id", sa.Integer(), autoincrement=False, nullable=False),
        sa.Column("account", sa.String(), nullable=False),
        sa.Column("username", sa.String(), nullable=False),
        sa.Column("generation", sa.String(), nullable=False),
        sa.Column("client_id", sa.String(), nullable=False),
        sa.Column("client_secret", sa.String(), nullable=False),
        sa.Column("access_token", sa.String(), nullable=False),
        sa.Column("refresh_token", sa.String(), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=True),
        sa.CheckConstraint("id = 1"),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_table(
        "film",
        sa.Column("tmdb_id", sa.Integer(), autoincrement=False, nullable=False),
        sa.Column("title", sa.String(), nullable=False),
        sa.Column("year", sa.Integer(), nullable=True),
        sa.Column("poster", sa.String(), nullable=True),
        sa.Column("overview", sa.String(), nullable=True),
        sa.Column("runtime", sa.Integer(), nullable=True),
        sa.Column("genres", postgresql.JSONB(), nullable=False),
        sa.Column("director", sa.String(), nullable=True),
        sa.Column("backdrop_url", sa.String(), nullable=True),
        sa.Column("fanart_thumb_url", sa.String(), nullable=True),
        sa.Column("youtube_trailer_key", sa.String(), nullable=True),
        sa.Column("details_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("details_retry_at", sa.DateTime(timezone=True), nullable=True),
        sa.PrimaryKeyConstraint("tmdb_id"),
    )
    op.create_index(
        "ix_film_title_trgm",
        "film",
        ["title"],
        postgresql_using="gin",
        postgresql_ops={"title": "public.gin_trgm_ops"},
    )
    op.create_table(
        "job",
        sa.Column("id", sa.BigInteger(), sa.Identity(), nullable=False),
        sa.Column("account", sa.String(), nullable=False),
        sa.Column("generation", sa.String(), nullable=False),
        sa.Column("state", sa.String(), nullable=False),
        sa.Column("stage", sa.String(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("finished_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("observed", sa.Integer(), nullable=False),
        sa.Column("changed", sa.Integer(), nullable=False),
        sa.Column("classified", sa.Integer(), nullable=False),
        sa.Column("matched", sa.Integer(), nullable=False),
        sa.Column("refreshed", sa.Integer(), nullable=False),
        sa.Column("issues", sa.Integer(), nullable=False),
        sa.Column("error", sa.String(), nullable=True),
        sa.CheckConstraint("state IN ('queued','running','completed','partial','failed','interrupted')"),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_job_history", "job", ["account", "id"])
    op.create_index("ix_job_queued", "job", ["id"], postgresql_where=sa.text("state = 'queued'"))
    op.create_index(
        "uq_job_active_connection",
        "job",
        ["account", "generation"],
        unique=True,
        postgresql_where=sa.text("state IN ('queued', 'running')"),
    )
    op.create_table(
        "release",
        sa.Column("id", sa.BigInteger(), sa.Identity(), nullable=False),
        sa.Column("account", sa.String(), nullable=False),
        sa.Column("torrent_id", sa.String(), nullable=False),
        sa.Column("name", sa.String(), nullable=False),
        sa.Column("torrent_bytes", sa.BigInteger(), nullable=False),
        sa.Column("added_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("available", sa.Boolean(), nullable=False),
        sa.Column("present", sa.Boolean(), nullable=False),
        sa.Column("parsed_title", sa.String(), nullable=True),
        sa.Column("parsed_year", sa.Integer(), nullable=True),
        sa.Column("kind", sa.String(), nullable=False),
        sa.Column("quality", sa.String(), nullable=True),
        sa.Column("parser_version", sa.Integer(), nullable=False),
        sa.Column("parse_retry_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("match_state", sa.String(), nullable=False),
        sa.Column("match_retry_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("film_id", sa.Integer(), nullable=True),
        sa.Column("match_revision", sa.Integer(), nullable=False),
        sa.CheckConstraint("kind IN ('movie', 'non_movie', 'unknown')"),
        sa.CheckConstraint(
            "match_state IN ('pending', 'matched', 'review', 'retry', 'manual_assigned', 'manual_excluded')",
            name="ck_release_match_state",
        ),
        sa.CheckConstraint(
            "(film_id IS NOT NULL) = (match_state IN ('matched', 'manual_assigned'))",
            name="ck_release_match_film",
        ),
        sa.CheckConstraint("torrent_bytes >= 0"),
        sa.CheckConstraint("NOT available OR present"),
        sa.ForeignKeyConstraint(
            ["film_id"],
            ["film.tmdb_id"],
        ),
        sa.PrimaryKeyConstraint("id"),
        sa.UniqueConstraint("account", "torrent_id"),
    )
    op.create_index(
        "ix_release_catalog",
        "release",
        ["account", "film_id"],
        postgresql_where=sa.text("present IS TRUE AND available IS TRUE"),
    )


def downgrade() -> None:
    for table in ("release", "job", "film", "connection"):
        op.drop_table(table)
