import os
import subprocess
import sys
import unittest
from pathlib import Path
from uuid import uuid4

from sqlalchemy import create_engine
from sqlalchemy.engine import make_url
from sqlalchemy.schema import CreateSchema, DropSchema

# Each test run uses a dedicated schema, even when pointed at the local development server.
test_url = make_url(
    os.environ.get("VAULT_TEST_DATABASE_URL", "postgresql+psycopg://vault:vault-local@127.0.0.1:55432/vault")
)
test_schema = f"vault_test_{uuid4().hex}"
admin_engine = create_engine(test_url, hide_parameters=True, connect_args={"connect_timeout": 5})
os.environ["DATABASE_URL"] = test_url.update_query_dict(
    {"options": f"-csearch_path={test_schema}"}
).render_as_string(hide_password=False)
os.environ["RD_API_TOKEN"] = ""
os.environ["TMDB_API_KEY"] = "fixture-tmdb"
os.environ["FANART_API_KEY"] = ""
os.environ["OLLAMA_API_KEY"] = ""
os.environ["IINA_ENABLED"] = "false"
os.environ["OLLAMA_URL"] = "http://127.0.0.1:1"
os.environ["OLLAMA_MODEL"] = "fixture-only"
os.environ["LOG_FORMAT"] = "json"

from fastapi.testclient import TestClient
from real_debrid_vault.database import engine
from real_debrid_vault.main import create_app
from real_debrid_vault.synchronization.contracts import (
    ConnectionSpec,
    MediaDetails,
    SourceEntry,
    SyncScope,
)
from real_debrid_vault.synchronization.models import Base, DebridConnection, DebridEntry
from sqlalchemy import delete
from sqlalchemy.orm import Session

LOCAL = {"X-Vault-Client": "local"}
BACKEND = Path(__file__).resolve().parents[1]


class DatabaseTestCase(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with admin_engine.begin() as connection:
            connection.execute(CreateSchema(test_schema))
        cls.addClassCleanup(cls.drop_schema)
        subprocess.run([sys.executable, "-B", "-m", "alembic", "upgrade", "head"], cwd=BACKEND, check=True)
        with engine.connect() as connection:
            current, release_schema = connection.exec_driver_sql(
                "SELECT current_schema(), relnamespace::regnamespace::text "
                "FROM pg_class WHERE oid = to_regclass('debrid_entry')"
            ).one()
            if (current, release_schema) != (test_schema, test_schema):
                raise RuntimeError("Tests require an isolated schema with its own debrid_entry table")

    @classmethod
    def drop_schema(cls):
        engine.dispose()
        try:
            with admin_engine.begin() as connection:
                connection.execute(DropSchema(test_schema, cascade=True))
        finally:
            admin_engine.dispose()

    def setUp(self):
        with Session(engine) as session:
            for table in reversed(Base.metadata.sorted_tables):
                session.execute(delete(table))
            session.commit()

    def account(self):
        with Session(engine) as session, session.begin():
            row = DebridConnection(
                provider="real_debrid",
                account_id=uuid4().hex,
                credentials={"access_token": "fixture-token"},
            )
            session.add(row)
            session.flush()
            return ConnectionSpec(connection_id=row.id, generation=row.generation)

    def client(self, host="127.0.0.1"):
        return TestClient(create_app(), base_url="http://localhost:8766", client=(host, 55000), headers=LOCAL)

    def sync_scope(self, *accounts):
        from real_debrid_vault.synchronization.repository import SyncRepository

        repo = SyncRepository(engine)
        specs = accounts or (self.account(),)
        scope = SyncScope(connections=specs, sync_epoch=repo.allocate_sync_epoch())
        repo.initialize_sync(scope)
        return repo, scope

    def seed_entry(self, *, associated=True, source_id="A", name="Original source name"):
        from sqlalchemy import select

        account = self.account()
        repo, scope = self.sync_scope(account)
        attempt = repo.start_scan(account, scope.sync_epoch, 1)
        repo.save_page(
            attempt,
            (SourceEntry(source_id=source_id, name=name, size_bytes=9_000_000_000, status="downloaded"),),
        )
        repo.finish_scan(attempt)
        with Session(engine) as session:
            entry_id = session.scalars(select(DebridEntry.id).where(DebridEntry.source_id == source_id)).one()
        media_id = None
        if associated:
            snapshot = repo.snapshot(scope, entry_id)
            media_id = repo.accept_media(
                scope.sync_epoch, snapshot, MediaDetails(tmdb_id=20, title="Fixture", year=2024), "2160p"
            )
        repo.close_sync(scope.sync_epoch)
        return account, entry_id, media_id
