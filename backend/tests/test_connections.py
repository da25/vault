import asyncio
from unittest.mock import patch

from support import DatabaseTestCase  # isort: split

import httpx
from provider_fixtures import DeviceProvider
from real_debrid_vault.connections import DeviceAuthorization, connected, disconnect
from real_debrid_vault.database import engine
from real_debrid_vault.errors import AppError
from real_debrid_vault.synchronization.contracts import SyncRequest
from real_debrid_vault.synchronization.models import DebridConnection
from sqlalchemy.orm import Session


class ConnectionsTests(DatabaseTestCase):
    def test_device_login_normalizes_accounts_and_reauthorization_keeps_identity(self):
        async def login(service):
            key, device = await service.start()
            self.assertEqual(device.user_code, "FIXTURE")
            self.assertEqual(await service.poll(key), "pending")
            with patch("real_debrid_vault.connections.monotonic", return_value=10**12):
                self.assertEqual(await service.poll(key), "expired")
            key, _ = await service.start()
            with patch(
                "real_debrid_vault.connections.monotonic", return_value=service.attempts[key].next_poll
            ):
                self.assertEqual(await service.poll(key), "pending")
            with patch(
                "real_debrid_vault.connections.monotonic", return_value=service.attempts[key].next_poll
            ):
                self.assertEqual(await service.poll(key), "connected")

        async def exercise():
            async with httpx.AsyncClient(transport=httpx.MockTransport(DeviceProvider())) as http:
                service = DeviceAuthorization(http)
                await login(service)
                with Session(engine) as session:
                    first = connected(session)[0]
                    generation = session.get(DebridConnection, first.id).generation
                await login(service)
                with Session(engine) as session:
                    second = connected(session)[0]
                    self.assertEqual(first.id, second.id)
                    self.assertEqual(second.account_id, "42")
                    self.assertNotEqual(session.get(DebridConnection, second.id).generation, generation)

        asyncio.run(exercise())

    def test_disconnect_revokes_authorization_and_active_sync_generation(self):
        account = self.account()
        repo, scope = self.sync_scope(account)
        disconnect(account.connection_id)
        disconnect(account.connection_id)
        with Session(engine) as session:
            self.assertEqual(connected(session), [])
            row = session.get(DebridConnection, account.connection_id)
            self.assertIsNone(row.credentials)
            self.assertNotEqual(row.generation, account.generation)
        with self.assertRaises(AppError):
            repo.connection_specs(SyncRequest(connection_ids=(account.connection_id,)))
        with self.assertRaises(AppError):
            repo.start_scan(account, scope.sync_epoch, 1)
