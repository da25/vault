from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, datetime, timedelta
from threading import Barrier

from support import DatabaseTestCase  # isort: split

import httpx
from real_debrid_vault.database import engine
from real_debrid_vault.synchronization.authorization import RealDebridCredentials, TokenStore
from real_debrid_vault.synchronization.models import DebridConnection
from sqlalchemy.orm import Session


class AuthorizationTests(DatabaseTestCase):
    def test_concurrent_refresh_accepts_one_token_without_changing_generation(self):
        account = self.account()
        store = TokenStore(engine)
        credentials = RealDebridCredentials(access_token="fixture-token")
        barrier = Barrier(2)

        def refresh(token):
            barrier.wait(timeout=5)
            return store._accept_refresh(
                account.connection_id,
                account.generation,
                credentials,
                httpx.Response(
                    200, json={"access_token": token, "refresh_token": "refresh-" + token, "expires_in": 3600}
                ),
            )

        with ThreadPoolExecutor(max_workers=2) as pool:
            tokens = list(pool.map(refresh, ["new-first", "new-second"]))
        self.assertEqual(tokens[0], tokens[1])
        with Session(engine) as session:
            row = session.get(DebridConnection, account.connection_id)
            self.assertEqual(row.credentials["access_token"], tokens[0])
            self.assertEqual(row.generation, account.generation)
            self.assertGreater(row.expires_at, datetime.now(UTC) + timedelta(minutes=59))
