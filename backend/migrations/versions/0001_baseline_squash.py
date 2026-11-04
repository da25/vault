"""squash_baseline — create all tables in final schema state.

This replaces the entire previous migration chain (which was broken for
fresh installs). All tables are created in their final post-refactoring form.

Revision ID: 0001_baseline
Revises: (none)
Create Date: 2026-11-04
"""
from typing import Sequence, Union

import sqlalchemy as sa
import sqlmodel
from alembic import op

revision: str = '0001_baseline'
down_revision: Union[str, Sequence[str], None] = None
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    # ── real_debrid_entry ────────────────────────────────────────────────────
    op.create_table(
        'real_debrid_entry',
        sa.Column('id',             sa.Integer(),  nullable=False),
        sa.Column('folder_name',    sa.String(),   nullable=False),
        sa.Column('file_size',      sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('rd_modified_at', sa.String(),   nullable=False, server_default=''),
        sa.Column('rd_torrent_id',  sa.String(),   nullable=True),
        sa.Column('parsed_title',   sa.String(),   nullable=True),
        sa.Column('parsed_year',    sa.String(),   nullable=True),
        sa.Column('is_movie',       sa.Boolean(),  nullable=True),
        sa.Column('edition',        sa.String(),   nullable=True),
        sa.Column('quality',        sa.String(),   nullable=True),
        sa.Column('codec',          sa.String(),   nullable=True),
        sa.Column('parse_confidence', sa.Float(), nullable=True),
        sa.Column('is_deleted',     sa.Boolean(),  nullable=False, server_default='0'),
        sa.Column('deleted_at',     sa.DateTime(), nullable=True),
        sa.Column('last_seen_at',   sa.DateTime(), nullable=True),
        sa.Column('sync_count',     sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('created_at',     sa.DateTime(), nullable=False),
        sa.Column('updated_at',     sa.DateTime(), nullable=False),
        sa.PrimaryKeyConstraint('id'),
        sa.UniqueConstraint('rd_torrent_id', name='uq_entry_rd_torrent_id'),
    )
    op.create_index('ix_real_debrid_entry_folder_name',   'real_debrid_entry', ['folder_name'])
    op.create_index('ix_real_debrid_entry_rd_torrent_id', 'real_debrid_entry', ['rd_torrent_id'])
    op.create_index('ix_real_debrid_entry_is_deleted',    'real_debrid_entry', ['is_deleted'])
    op.create_index('ix_real_debrid_entry_is_movie',      'real_debrid_entry', ['is_movie'])

    # ── movie ─────────────────────────────────────────────────────────────────
    op.create_table(
        'movie',
        sa.Column('id',                  sa.Integer(), nullable=False),
        sa.Column('tmdb_id',             sa.Integer(), nullable=True),
        sa.Column('is_active',           sa.Boolean(), nullable=False, server_default='1'),
        sa.Column('parsed_title',        sa.String(),  nullable=False, server_default=''),
        sa.Column('title',               sa.String(),  nullable=False, server_default=''),
        sa.Column('year',                sa.String(),  nullable=False, server_default=''),
        sa.Column('poster',              sa.String(),  nullable=False, server_default=''),
        sa.Column('overview',            sa.String(),  nullable=True),
        sa.Column('director',            sa.String(),  nullable=True),
        sa.Column('runtime',             sa.Integer(), nullable=True),
        sa.Column('genres',              sa.String(),  nullable=True),
        sa.Column('vote_average',        sa.Float(),   nullable=True),
        sa.Column('tagline',             sa.String(),  nullable=True),
        sa.Column('backdrop_url',        sa.String(),  nullable=True),
        sa.Column('fanart_thumb_url',    sa.String(),  nullable=True),
        sa.Column('youtube_trailer_key', sa.String(),  nullable=True),
        sa.Column('enriched_at',         sa.DateTime(), nullable=True),
        sa.Column('created_at',          sa.DateTime(), nullable=False),
        sa.Column('updated_at',          sa.DateTime(), nullable=False),
        sa.PrimaryKeyConstraint('id'),
        sa.UniqueConstraint('tmdb_id', name='uq_movie_tmdb_id'),
    )
    op.create_index('ix_movie_tmdb_id',   'movie', ['tmdb_id'])
    op.create_index('ix_movie_is_active', 'movie', ['is_active'])

    # ── movie_version ─────────────────────────────────────────────────────────
    op.create_table(
        'movie_version',
        sa.Column('id',         sa.Integer(), nullable=False),
        sa.Column('movie_id',   sa.Integer(), nullable=False),
        sa.Column('entry_id',   sa.Integer(), nullable=False),
        sa.Column('priority',   sa.Integer(), nullable=True),
        sa.Column('created_at', sa.DateTime(), nullable=False),
        sa.Column('updated_at', sa.DateTime(), nullable=False),
        sa.ForeignKeyConstraint(['movie_id'], ['movie.id'],            ondelete='CASCADE'),
        sa.ForeignKeyConstraint(['entry_id'], ['real_debrid_entry.id'], ondelete='CASCADE'),
        sa.PrimaryKeyConstraint('id'),
        sa.UniqueConstraint('entry_id', name='uq_movie_version_entry_id'),
    )
    op.create_index('ix_movie_version_movie_id', 'movie_version', ['movie_id'])
    op.create_index('ix_movie_version_entry_id', 'movie_version', ['entry_id'])

    # ── sync_run ─────────────────────────────────────────────────────────────
    op.create_table(
        'sync_run',
        sa.Column('id',                 sa.Integer(), nullable=False),
        sa.Column('started_at',         sa.DateTime(), nullable=False),
        sa.Column('finished_at',        sa.DateTime(), nullable=True),
        sa.Column('structural_status',  sa.String(),   nullable=False, server_default='running'),
        sa.Column('enrich_status',      sa.String(),   nullable=False, server_default='pending'),
        sa.Column('entries_added',      sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('entries_updated',    sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('entries_deleted',    sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('movies_created',     sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('movies_updated',     sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('movies_deactivated', sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('parsed',             sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('enriched',           sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('enrich_failed',      sa.Integer(),  nullable=False, server_default='0'),
        sa.Column('error',              sa.String(),   nullable=True),
        sa.Column('created_at',         sa.DateTime(), nullable=False),
        sa.Column('updated_at',         sa.DateTime(), nullable=False),
        sa.PrimaryKeyConstraint('id'),
    )
    op.create_index('ix_sync_run_structural_status', 'sync_run', ['structural_status'])
    op.create_index('ix_sync_run_enrich_status',     'sync_run', ['enrich_status'])

    # ── rd_connection ─────────────────────────────────────────────────────────
    op.create_table(
        'rd_connection',
        sa.Column('id',            sa.Integer(), nullable=False),
        sa.Column('client_id',     sa.String(),  nullable=False),
        sa.Column('client_secret', sa.String(),  nullable=False),
        sa.Column('access_token',  sa.String(),  nullable=False),
        sa.Column('refresh_token', sa.String(),  nullable=False),
        sa.Column('expires_at',    sa.DateTime(), nullable=True),
        sa.Column('rd_username',   sa.String(),  nullable=True),
        sa.Column('rd_email',      sa.String(),  nullable=True),
        sa.Column('rd_avatar',     sa.String(),  nullable=True),
        sa.Column('created_at',    sa.DateTime(), nullable=False),
        sa.Column('updated_at',    sa.DateTime(), nullable=False),
        sa.PrimaryKeyConstraint('id'),
    )


def downgrade() -> None:
    op.drop_table('rd_connection')
    op.drop_table('sync_run')
    op.drop_table('movie_version')
    op.drop_table('movie')
    op.drop_table('real_debrid_entry')
