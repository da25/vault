"""HTTP failure policy through ASGI, without a live provider or Temporal connection."""

import unittest
from datetime import UTC, datetime
from types import SimpleNamespace
from unittest.mock import Mock, patch

import httpx
import psycopg
from real_debrid_vault.api import health
from real_debrid_vault.api.deps import services
from real_debrid_vault.api.errors import temporal_call
from real_debrid_vault.database import get_session
from real_debrid_vault.errors import AppError, ProviderError
from real_debrid_vault.main import create_app
from sqlalchemy.exc import IntegrityError, OperationalError, ProgrammingError
from temporalio.api.taskqueue.v1 import PollerInfo
from temporalio.exceptions import WorkflowAlreadyStartedError
from temporalio.service import RPCError, RPCStatusCode


class HttpErrorTests(unittest.IsolatedAsyncioTestCase):
    async def test_error_categories_problem_headers_and_private_detail_redaction(self):
        app = create_app()
        app.dependency_overrides[services] = lambda: SimpleNamespace(device_authorization=None)
        secret = "synthetic-private-input"
        failures = {
            "conflict": (AppError("connection_changed", "Connection changed"), 409),
            "outage": (OperationalError("SELECT 1", {}, psycopg.OperationalError(secret)), 503),
            "sqlbug": (ProgrammingError("BROKEN SQL", {}, psycopg.errors.SyntaxError(secret)), 500),
            "constraint": (IntegrityError("INSERT", {}, psycopg.errors.UniqueViolation(secret)), 500),
            "unexpected": (RuntimeError(secret), 500),
            "provider": (ProviderError("Real-Debrid"), 503),
            "rpc": (RPCError(secret, RPCStatusCode.UNAVAILABLE, b""), 503),
            "rpcbug": (RPCError(secret, RPCStatusCode.INVALID_ARGUMENT, b""), 500),
            "running": (WorkflowAlreadyStartedError("vault-sync", "SyncWorkflow"), 409),
        }

        @app.get("/probe/{kind}")
        async def fail(kind: str):
            raise failures[kind][0]

        @app.get("/probe-lazy")
        async def lazy():
            with temporal_call():
                raise RuntimeError("Failed client connect: " + secret)

        transport = httpx.ASGITransport(app=app, raise_app_exceptions=False, client=("127.0.0.1", 1234))
        async with httpx.AsyncClient(
            transport=transport, base_url="http://localhost", headers={"X-Vault-Client": "local"}
        ) as client:
            for kind, (_, status) in failures.items():
                with self.subTest(kind=kind):
                    response = await client.get("/probe/" + kind)
                    self.assertEqual(response.status_code, status, response.text)
                    self.assertEqual(response.headers["content-type"], "application/problem+json")
                    self.assertNotIn(secret, response.text)
                    self.assertEqual(len(response.content), int(response.headers["content-length"]))
                    self.assertTrue(response.json()["instance"].endswith(response.headers["x-request-id"]))
            self.assertEqual((await client.get("/probe-lazy")).status_code, 503)
            response = await client.post("/api/auth/device/poll", json={"attempt": secret[:4]})
            self.assertEqual(response.status_code, 422)
            self.assertEqual(response.json()["errors"][0]["loc"], ["body", "attempt"])
            self.assertNotIn("input", response.json()["errors"][0])

    async def test_dependency_health_distinguishes_api_readiness_from_worker_availability(self):
        app = create_app()

        async def serving(**kwargs):
            return True

        async def queue(*args, **kwargs):
            poller = PollerInfo(identity="synthetic-worker")
            poller.last_access_time.FromDatetime(datetime.now(UTC))
            return SimpleNamespace(pollers=[poller])

        async def empty(*args, **kwargs):
            return SimpleNamespace(pollers=[])

        temporal = SimpleNamespace(
            service_client=SimpleNamespace(check_health=serving),
            workflow_service=SimpleNamespace(describe_task_queue=queue),
        )
        resources = SimpleNamespace(
            temporal=temporal, temporal_settings=SimpleNamespace(namespace="test", task_queue="test")
        )
        app.dependency_overrides[services] = lambda: resources
        app.dependency_overrides[get_session] = lambda: SimpleNamespace(execute=Mock())
        transport = httpx.ASGITransport(app=app, client=("127.0.0.1", 1234))
        with patch.object(health, "database_health", return_value=health.ComponentHealth(status="up")):
            async with httpx.AsyncClient(transport=transport, base_url="http://localhost") as client:
                self.assertEqual((await client.get("/health/dependencies")).status_code, 200)
                temporal.workflow_service.describe_task_queue = empty
                response = await client.get("/health/dependencies")
                self.assertEqual(response.status_code, 503)
                self.assertEqual(response.json()["components"]["worker"]["status"], "down")
                self.assertEqual((await client.get("/ready")).status_code, 200)
