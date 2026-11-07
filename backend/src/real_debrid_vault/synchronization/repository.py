"""Short, guarded PostgreSQL transactions. Provider/model I/O stays outside them."""

from uuid import UUID

import structlog
from sqlalchemy import Engine, delete, func, select, update
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session

from real_debrid_vault.errors import AppError
from real_debrid_vault.synchronization.contracts import (
    ConnectionSpec,
    EntryBatch,
    EntrySnapshot,
    MediaDetails,
    ScanAttempt,
    SourceEntry,
    SyncRequest,
    SyncScope,
)
from real_debrid_vault.synchronization.models import (
    DebridConnection,
    DebridEntry,
    EntryMedia,
    Media,
    sync_epoch_sequence,
)

log = structlog.get_logger(__name__)


class SyncRepository:
    def __init__(self, engine: Engine):
        self.engine = engine

    def connection_specs(self, request: SyncRequest) -> tuple[ConnectionSpec, ...]:
        """Submission only reads account identities; Temporal decides whether it can start."""
        with Session(self.engine) as session:
            rows = session.scalars(
                select(DebridConnection)
                .where(
                    DebridConnection.id.in_(request.connection_ids), DebridConnection.credentials.is_not(None)
                )
                .order_by(DebridConnection.id)
            ).all()
            if len(rows) != len(request.connection_ids):
                raise AppError("connection_not_found", "A selected connection is not connected")
            return tuple(ConnectionSpec(connection_id=row.id, generation=row.generation) for row in rows)

    def allocate_sync_epoch(self) -> int:
        """Commit before publishing outside PostgreSQL; discarded retries merely leave gaps."""
        with Session(self.engine) as session, session.begin():
            epoch = session.scalars(select(sync_epoch_sequence.next_value())).one()
        return epoch

    def initialize_sync(self, scope: SyncScope) -> None:
        selected = {spec.connection_id: spec for spec in scope.connections}
        with Session(self.engine) as session, session.begin():
            rows = session.scalars(
                select(DebridConnection).order_by(DebridConnection.id).with_for_update()
            ).all()
            if not selected.keys() <= {row.id for row in rows}:
                raise AppError("connection_not_found", "A selected connection no longer exists")
            for row in rows:
                spec = selected.get(row.id)
                if row.sync_epoch > scope.sync_epoch:
                    raise AppError("stale_sync", "A newer sync has replaced this operation")
                if spec is not None and (row.credentials is None or row.generation != spec.generation):
                    raise AppError("connection_changed", "Connection authorization changed")
                if row.sync_epoch == scope.sync_epoch:
                    if row.writes_allowed != (spec is not None):
                        raise AppError("sync_closed", "This sync no longer permits writes for its selection")
                    continue
                row.sync_epoch = scope.sync_epoch
                row.writes_allowed = spec is not None
                row.scan_attempt = 0
                row.scan_id = None
        log.info("Sync connections initialized", command=scope)

    def _connection(self, session: Session, spec: ConnectionSpec, epoch: int) -> DebridConnection:
        row = session.scalar(
            select(DebridConnection).where(DebridConnection.id == spec.connection_id).with_for_update()
        )
        if row is None:
            raise AppError("connection_not_found", "Connection no longer exists")
        if row.sync_epoch != epoch:
            raise AppError("stale_sync", "A newer sync has replaced this operation")
        if not row.writes_allowed:
            raise AppError("sync_closed", "This sync no longer permits automatic writes")
        if row.credentials is None or row.generation != spec.generation:
            raise AppError("connection_changed", "Connection authorization changed during sync")
        return row

    def start_scan(self, spec: ConnectionSpec, epoch: int, attempt: int) -> ScanAttempt:
        with Session(self.engine) as session, session.begin():
            row = self._connection(session, spec, epoch)
            if attempt < row.scan_attempt:
                raise AppError("stale_scan", "A newer scan attempt has replaced this one")
            if attempt > row.scan_attempt:
                marker = session.scalars(select(func.uuidv7())).one()
                row.scan_id = marker
                row.scan_attempt = attempt
            if row.scan_id is None:
                raise AppError("invalid_scan", "The scan attempt has no registered marker")
            registered = ScanAttempt(connection=spec, sync_epoch=epoch, scan_id=row.scan_id, attempt=attempt)
        log.info("Scan attempt registered", attempt=registered)
        return registered

    def _scan(self, session: Session, attempt: ScanAttempt) -> DebridConnection:
        row = self._connection(session, attempt.connection, attempt.sync_epoch)
        if row.scan_attempt != attempt.attempt or row.scan_id != attempt.scan_id:
            raise AppError("stale_scan", "A newer scan attempt has replaced this one")
        return row

    def save_page(self, attempt: ScanAttempt, entries: tuple[SourceEntry, ...]) -> None:
        with Session(self.engine) as session, session.begin():
            row = self._scan(session, attempt)
            if entries:
                statement = insert(DebridEntry).values(
                    [
                        {**entry.model_dump(), "connection_id": row.id, "last_seen_scan_id": attempt.scan_id}
                        for entry in entries
                    ]
                )
                saved = (
                    session.execute(
                        statement.on_conflict_do_update(
                            constraint="uq_debrid_entry_source",
                            set_={"last_seen_scan_id": attempt.scan_id, "status": statement.excluded.status},
                            where=DebridEntry.last_seen_scan_id.is_distinct_from(
                                statement.excluded.last_seen_scan_id
                            ),
                        ).returning(*DebridEntry.__table__.c)
                    )
                    .mappings()
                    .all()
                )
                if len(saved) != len(entries):
                    raise AppError("incomplete_snapshot", "The provider repeated an entry across pages")
        log.info("Source page committed", attempt=attempt, entries=saved if entries else [])

    def finish_scan(self, attempt: ScanAttempt) -> None:
        with Session(self.engine) as session, session.begin():
            row = self._scan(session, attempt)
            deleted = (
                session.execute(
                    delete(DebridEntry)
                    .where(
                        DebridEntry.connection_id == row.id,
                        DebridEntry.last_seen_scan_id.is_distinct_from(attempt.scan_id),
                    )
                    .returning(*DebridEntry.__table__.c)
                )
                .mappings()
                .all()
            )
        log.info("Connection scan committed", attempt=attempt, deleted_entries=deleted)

    def close_sync(self, epoch: int) -> None:
        with Session(self.engine) as session, session.begin():
            # Match initialization's lock order; revoke all obsolete permissions together.
            session.execute(select(DebridConnection.id).order_by(DebridConnection.id).with_for_update()).all()
            session.execute(
                update(DebridConnection)
                .where(DebridConnection.sync_epoch <= epoch)
                .values(sync_epoch=epoch, writes_allowed=False, scan_attempt=0, scan_id=None)
            )
        log.info("Sync write permission revoked", command={"sync_epoch": epoch})

    def select_batch(self, connection_ids: tuple[UUID, ...], after: UUID | None, limit: int) -> EntryBatch:
        with Session(self.engine) as session:
            query = select(DebridEntry.id).where(
                DebridEntry.connection_id.in_(connection_ids),
                ~select(EntryMedia.entry_id).where(EntryMedia.entry_id == DebridEntry.id).exists(),
            )
            if after is not None:
                query = query.where(DebridEntry.id > after)
            ids = tuple(session.scalars(query.order_by(DebridEntry.id).limit(limit + 1)))
            selected = ids[:limit]
            result = EntryBatch(
                entry_ids=selected, next_cursor=selected[-1] if selected else after, has_more=len(ids) > limit
            )
        log.info(
            "Identification batch selected",
            request={"connection_ids": connection_ids, "after": after, "limit": limit},
            response=result,
        )
        return result

    def _entry(
        self, session: Session, spec: ConnectionSpec, epoch: int, entry_id: UUID
    ) -> DebridEntry | None:
        self._connection(session, spec, epoch)
        return session.scalar(
            select(DebridEntry)
            .where(DebridEntry.id == entry_id, DebridEntry.connection_id == spec.connection_id)
            .with_for_update()
        )

    def snapshot(self, scope: SyncScope, entry_id: UUID) -> EntrySnapshot | None:
        with Session(self.engine) as session, session.begin():
            connection_id = session.scalar(
                select(DebridEntry.connection_id).where(DebridEntry.id == entry_id)
            )
            spec = next((spec for spec in scope.connections if spec.connection_id == connection_id), None)
            if spec is None:
                return None
            entry = self._entry(session, spec, scope.sync_epoch, entry_id)
            if entry is None:
                return None
            if session.get(EntryMedia, entry_id):
                return None
            return EntrySnapshot(
                entry_id=entry.id,
                source_id=entry.source_id,
                connection_id=spec.connection_id,
                generation=spec.generation,
                name=entry.name,
            )

    @staticmethod
    def _media_id(session: Session, media: MediaDetails) -> UUID:
        statement = (
            insert(Media)
            .values(media.model_dump())
            .on_conflict_do_nothing(constraint="uq_media_tmdb")
            .returning(Media.id)
        )
        media_id = session.scalar(statement)
        if media_id is None:
            media_id = session.scalars(
                select(Media.id).where(Media.type == media.type, Media.tmdb_id == media.tmdb_id)
            ).one()
        return media_id

    def accept_media(
        self, epoch: int, snapshot: EntrySnapshot, media: MediaDetails, resolution: str | None
    ) -> UUID | None:
        spec = ConnectionSpec(connection_id=snapshot.connection_id, generation=snapshot.generation)
        with Session(self.engine) as session, session.begin():
            entry = self._entry(session, spec, epoch, snapshot.entry_id)
            if entry is None:
                log.info("Media association skipped", entry=snapshot, result={"reason": "entry_removed"})
                return None
            association = session.get(EntryMedia, entry.id)
            if association:
                log.info(
                    "Media association retained",
                    entry=snapshot,
                    association={
                        "entry_id": association.entry_id,
                        "media_id": association.media_id,
                        "video_resolution": association.video_resolution,
                    },
                )
                return association.media_id
            media_id = self._media_id(session, media)
            association = EntryMedia(entry_id=entry.id, media_id=media_id, video_resolution=resolution)
            session.add(association)
            session.flush()
            committed = {"entry_id": entry.id, "media_id": media_id, "video_resolution": resolution}
        log.info("Media association committed", entry=snapshot, media=media, association=committed)
        return media_id
