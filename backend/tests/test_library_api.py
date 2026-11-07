from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from support import DatabaseTestCase  # isort: split

import httpx
from fastapi.testclient import TestClient
from provider_fixtures import provider
from real_debrid_vault.main import create_app
from real_debrid_vault.temporal.client import WORKFLOW_ID
from temporalio.client import WorkflowExecutionStatus
from temporalio.exceptions import WorkflowAlreadyStartedError
from temporalio.service import RPCError, RPCStatusCode


class LibraryApiTests(DatabaseTestCase):
    def client_with_upstreams(self):
        return TestClient(
            create_app(transport=httpx.MockTransport(provider)),
            base_url="http://localhost:8766",
            headers={"X-Vault-Client": "local"},
            client=("127.0.0.1", 55000),
        )

    def test_read_only_media_projection_and_playback(self):
        account, entry_id, media_id = self.seed_entry()
        with self.client_with_upstreams() as client:
            self.assertEqual(client.get("/api/connections").json()[0]["id"], str(account.connection_id))
            self.assertNotIn("credentials", client.get("/api/connections").text)
            media = client.get("/api/media?type=movie").json()
            self.assertEqual(media[0]["id"], str(media_id))
            self.assertNotIn("imdb_id", media[0])
            self.assertEqual(client.get("/api/media?type=tv").status_code, 422)
            self.assertEqual(client.get("/api/media?search=%25").json(), [])
            self.assertEqual(
                client.get(f"/api/media/{media_id}/entries").json()[0]["video_resolution"], "2160p"
            )
            sizes = client.get(f"/api/media/{media_id}/entry-sizes")
            self.assertEqual(sizes.json(), [{"entry_id": str(entry_id), "bytes": 9_000_000_000}])
            response = client.post("/api/play", json={"entry_id": str(entry_id)})
            self.assertEqual(response.status_code, 200, response.text)
            playlist = client.get(response.json()["playlist_url"])
            self.assertEqual(playlist.status_code, 200)
            stream = client.get(playlist.text.splitlines()[-1], follow_redirects=False)
            self.assertEqual(stream.status_code, 307)
            self.assertEqual(stream.headers["location"], "https://cdn.example.test/film.mkv")
            for method in ["put", "delete"]:
                self.assertEqual(getattr(client, method)(f"/api/entries/{entry_id}/media").status_code, 404)

    def test_unlinked_entries_and_pagination(self):
        _, entry_id, _ = self.seed_entry(associated=False)
        with self.client_with_upstreams() as client:
            self.assertEqual(client.get("/api/media").json(), [])
            self.assertEqual(client.get("/api/entries/unlinked").json()[0]["id"], str(entry_id))
            self.assertEqual(client.get("/api/entries/unlinked?offset=1").json(), [])
            self.assertEqual(client.get("/api/media?limit=101").status_code, 422)

    def test_sync_submission_status_cancellation_and_conflict(self):
        account = self.account()
        with self.client_with_upstreams() as client:
            temporal = client.app.state.services.temporal
            handle = SimpleNamespace(result_run_id="fixture-run")
            with patch.object(temporal, "start_workflow", new=AsyncMock(return_value=handle)) as start:
                self.assertEqual(client.post("/api/sync", json={"connection_ids": []}).status_code, 422)
                response = client.post("/api/sync", json={"connection_ids": [str(account.connection_id)]})
                self.assertEqual(response.status_code, 202, response.text)
                self.assertEqual(
                    response.json(), {"run_id": "fixture-run", "execution_status": "RUNNING", "result": None}
                )
                self.assertEqual(start.call_args.kwargs["id"], WORKFLOW_ID)
                self.assertEqual(start.call_args.args[1].connections, (account,))
            with patch.object(
                temporal,
                "start_workflow",
                new=AsyncMock(side_effect=WorkflowAlreadyStartedError(WORKFLOW_ID, "SyncWorkflow")),
            ):
                self.assertEqual(
                    client.post(
                        "/api/sync", json={"connection_ids": [str(account.connection_id)]}
                    ).status_code,
                    409,
                )
            handle = SimpleNamespace(
                describe=AsyncMock(
                    return_value=SimpleNamespace(
                        status=WorkflowExecutionStatus.COMPLETED, run_id="fixture-run"
                    )
                ),
                result=AsyncMock(return_value="completed"),
                cancel=AsyncMock(),
            )
            with patch.object(temporal, "get_workflow_handle", return_value=handle):
                self.assertEqual(
                    client.get("/api/sync/current").json(),
                    {"run_id": "fixture-run", "execution_status": "COMPLETED", "result": "completed"},
                )
                self.assertEqual(client.post("/api/sync/cancel").status_code, 202)
                handle.result.side_effect = RPCError("Unavailable", RPCStatusCode.UNAVAILABLE, b"")
                self.assertIsNone(client.get("/api/sync/current").json()["result"])
            self.assertEqual(client.get("/api/sync").status_code, 405)

    def test_start_timeout_reports_uncertainty_without_private_details(self):
        account = self.account()
        with self.client_with_upstreams() as client:
            temporal = client.app.state.services.temporal
            with patch.object(
                temporal, "start_workflow", new=AsyncMock(side_effect=TimeoutError("private-detail"))
            ):
                response = client.post("/api/sync", json={"connection_ids": [str(account.connection_id)]})
            self.assertEqual(response.status_code, 503)
            self.assertEqual(response.json()["code"], "sync_start_unconfirmed")
            self.assertNotIn("private-detail", response.text)
            self.assertEqual(response.headers["content-type"], "application/problem+json")
