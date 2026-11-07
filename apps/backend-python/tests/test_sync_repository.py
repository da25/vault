"""Real PostgreSQL invariants; each class owns a disposable schema."""

from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
from unittest.mock import patch

from support import DatabaseTestCase  # isort: split

from alembic.autogenerate import compare_metadata
from alembic.migration import MigrationContext
from real_debrid_vault.connections import disconnect
from real_debrid_vault.database import engine
from real_debrid_vault.errors import AppError
from real_debrid_vault.synchronization.contracts import MediaDetails, SourceEntry, SyncRequest, SyncScope
from real_debrid_vault.synchronization.models import Base, DebridConnection, DebridEntry, EntryMedia, Media
from sqlalchemy import func, select
from sqlalchemy.orm import Session


class SyncRepositoryTests(DatabaseTestCase):
    def setUp(self):
        super().setUp()
        self.first, self.second = self.account(), self.account()
        self.repo, self.scope = self.sync_scope(self.first)

    def source(self, source_id, name=None):
        return SourceEntry(source_id=source_id, name=name or source_id, size_bytes=100, status="downloaded")

    def rows(self, connection=None):
        with Session(engine) as session:
            return list(
                session.scalars(
                    select(DebridEntry)
                    .where(DebridEntry.connection_id == (connection or self.first).connection_id)
                    .order_by(DebridEntry.source_id)
                )
            )

    def scan(self, sources, *, attempt=1, account=None, scope=None):
        scan = self.repo.start_scan(account or self.first, (scope or self.scope).sync_epoch, attempt)
        self.repo.save_page(scan, tuple(self.source(s) for s in sources))
        self.repo.finish_scan(scan)
        return scan

    def test_postgres_generated_ids_and_schema_match(self):
        attempt = self.scan(["A"])
        with Session(engine) as session:
            row = session.get(DebridConnection, self.first.connection_id)
            self.assertEqual(
                [row.id.version, row.generation.version, attempt.scan_id.version, self.rows()[0].id.version],
                [7] * 4,
            )
        with engine.connect() as connection:
            self.assertEqual(compare_metadata(MigrationContext.configure(connection), Base.metadata), [])

    def test_initialization_is_idempotent_and_selection_is_read_only(self):
        attempt = self.repo.start_scan(self.first, self.scope.sync_epoch, 1)
        self.repo.initialize_sync(self.scope)
        self.assertEqual(self.repo.start_scan(self.first, self.scope.sync_epoch, 1), attempt)
        specs = self.repo.connection_specs(SyncRequest(connection_ids=[self.first.connection_id]))
        self.assertEqual(specs, (self.first,))
        self.repo.close_sync(self.scope.sync_epoch)
        with self.assertRaises(AppError):
            self.repo.initialize_sync(self.scope)

    def test_retry_restarts_scan_without_losing_committed_entries_and_fences_old_attempt(self):
        self.scan(["A", "B"])
        epoch = self.repo.allocate_sync_epoch()
        scope = SyncScope(connections=(self.first,), sync_epoch=epoch)
        self.repo.initialize_sync(scope)
        old = self.repo.start_scan(self.first, epoch, 1)
        self.repo.save_page(old, (self.source("C"),))
        # An interrupted scan must not delete A or B.
        self.assertEqual([r.source_id for r in self.rows()], ["A", "B", "C"])
        retry = self.repo.start_scan(self.first, epoch, 2)
        with self.assertRaises(AppError):
            self.repo.save_page(old, (self.source("D"),))
        with self.assertRaises(AppError):
            self.repo.finish_scan(old)
        self.repo.save_page(retry, (self.source("B"), self.source("C")))
        self.repo.finish_scan(retry)
        self.assertEqual([r.source_id for r in self.rows()], ["B", "C"])

    def test_repeated_ids_roll_back_entire_page(self):
        scan = self.repo.start_scan(self.first, self.scope.sync_epoch, 1)
        self.repo.save_page(scan, (self.source("A"),))
        with self.assertRaises(AppError):
            self.repo.save_page(scan, (self.source("A"), self.source("B")))
        self.assertEqual([r.source_id for r in self.rows()], ["A"])

    def test_successful_scan_deletes_only_its_connection_and_cascades_associations(self):
        self.scan(["A"])
        snapshot = self.repo.snapshot(self.scope, self.rows()[0].id)
        self.repo.accept_media(
            self.scope.sync_epoch, snapshot, MediaDetails(tmdb_id=20, title="Fixture"), "1080p"
        )
        _, other = self.sync_scope(self.first, self.second)
        self.scan(["B"], account=self.second, scope=other)
        self.scan([], scope=other)
        self.assertEqual(self.rows(), [])
        self.assertEqual([r.source_id for r in self.rows(self.second)], ["B"])
        with Session(engine) as session:
            self.assertEqual(session.scalar(select(func.count()).select_from(EntryMedia)), 0)

    def test_new_epoch_disconnect_and_closure_reject_stale_writes(self):
        self.scan(["A"])
        snapshot = self.repo.snapshot(self.scope, self.rows()[0].id)
        _, newer = self.sync_scope(self.second)
        with self.assertRaises(AppError):
            self.repo.accept_media(
                self.scope.sync_epoch, snapshot, MediaDetails(tmdb_id=20, title="Fixture"), None
            )
        self.repo.close_sync(self.scope.sync_epoch)
        with Session(engine) as session:
            self.assertTrue(session.get(DebridConnection, self.second.connection_id).writes_allowed)
        disconnect(self.second.connection_id)
        with self.assertRaises(AppError):
            self.repo.start_scan(self.second, newer.sync_epoch, 1)
        self.repo.close_sync(newer.sync_epoch)
        with self.assertRaises(AppError):
            self.repo.start_scan(self.first, newer.sync_epoch, 1)

    def test_concurrent_association_delivery_is_immutable_and_idempotent(self):
        self.scan(["A", "B"])
        a, b = (self.repo.snapshot(self.scope, r.id) for r in self.rows())
        barrier = Barrier(2)

        def accept():
            barrier.wait(timeout=5)
            return self.repo.accept_media(
                self.scope.sync_epoch, a, MediaDetails(tmdb_id=20, title="Fixture"), "1080p"
            )

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda _: accept(), range(2)))
        self.assertEqual(results[0], results[1])
        self.assertEqual(results[0].version, 7)
        retained = self.repo.accept_media(
            self.scope.sync_epoch, a, MediaDetails(tmdb_id=21, title="Wrong replacement"), "2160p"
        )
        shared = self.repo.accept_media(
            self.scope.sync_epoch, b, MediaDetails(tmdb_id=20, title="Fixture"), "2160p"
        )
        self.assertEqual((retained, shared), (results[0], results[0]))
        with Session(engine) as session:
            self.assertEqual(session.get(EntryMedia, a.entry_id).video_resolution, "1080p")
            self.assertEqual(session.get(EntryMedia, b.entry_id).video_resolution, "2160p")
            self.assertEqual(session.scalar(select(func.count()).select_from(Media)), 1)

    def test_association_and_media_creation_roll_back_together(self):
        self.scan(["A"])
        snapshot = self.repo.snapshot(self.scope, self.rows()[0].id)
        original = Session.flush

        def fail_association(session, *args, **kwargs):
            if any(isinstance(row, EntryMedia) for row in session.new):
                raise ValueError("Synthetic insert failure")
            return original(session, *args, **kwargs)

        with patch.object(Session, "flush", fail_association), self.assertRaises(ValueError):
            self.repo.accept_media(
                self.scope.sync_epoch, snapshot, MediaDetails(tmdb_id=20, title="Fixture"), None
            )
        with Session(engine) as session:
            self.assertEqual(session.scalar(select(func.count()).select_from(Media)), 0)

    def test_keyset_batches_skip_linked_entries_and_do_not_revisit_unresolved_entries(self):
        self.scan(["A", "B", "C", "D"])
        rows = sorted(self.rows(), key=lambda row: row.id)
        snapshot = self.repo.snapshot(self.scope, rows[1].id)
        self.repo.accept_media(
            self.scope.sync_epoch, snapshot, MediaDetails(tmdb_id=20, title="Fixture"), None
        )
        first = self.repo.select_batch((self.first.connection_id,), None, 2)
        self.assertEqual(first.entry_ids, (rows[0].id, rows[2].id))
        self.assertTrue(first.has_more)
        last = self.repo.select_batch((self.first.connection_id,), first.next_cursor, 2)
        self.assertEqual(last.entry_ids, (rows[3].id,))
        self.assertFalse(last.has_more)
