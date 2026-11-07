import subprocess
import sys

from support import BACKEND, DatabaseTestCase  # isort: split

from alembic.autogenerate import compare_metadata
from alembic.migration import MigrationContext
from real_debrid_vault.database import engine
from real_debrid_vault.synchronization.models import Base


class MigrationTests(DatabaseTestCase):
    def test_latest_downgrade_upgrade_and_schema_match(self):
        for direction, target in [("downgrade", "-1"), ("upgrade", "head")]:
            subprocess.run(
                [sys.executable, "-B", "-m", "alembic", direction, target], cwd=BACKEND, check=True
            )
        with engine.connect() as connection:
            self.assertEqual(compare_metadata(MigrationContext.configure(connection), Base.metadata), [])
