import json
import unittest
from dataclasses import dataclass
from unittest.mock import patch
from uuid import UUID

from pydantic import SecretStr
from real_debrid_vault.config import Settings
from real_debrid_vault.logging_config import REDACTED, serialize
from real_debrid_vault.synchronization.contracts import SourceEntry


class LoggingTests(unittest.TestCase):
    def test_http_boundary_redacts_without_configured_logging(self):
        import httpx
        from real_debrid_vault.providers.http import http_exchange, log_response
        from structlog.testing import capture_logs

        request = {
            "headers": {"Authorization": "Bearer boundary-secret"},
            "params": {"api_key": "key-secret"},
        }
        response = httpx.Response(
            200,
            json={"access_token": "response-secret", "links": ["https://real-debrid.com/d/private"]},
        )

        class UpstreamFailure(Exception):
            def __init__(self):
                super().__init__("Provider failed")
                self.body = {"access_token": "error-secret"}

        with capture_logs() as logs:
            with http_exchange("Fixture", request) as started:
                log_response(response, started)
            with self.assertRaises(UpstreamFailure), http_exchange("Fixture", request):
                raise UpstreamFailure()
        rendered = json.dumps(logs)
        for secret in ("boundary-secret", "key-secret", "response-secret", "error-secret", "/d/private"):
            self.assertNotIn(secret, rendered)
        self.assertEqual(request["params"]["api_key"], "key-secret")

    def test_complete_models_are_preserved(self):
        candidate = SourceEntry(
            source_id="1", name="Unchanged original entry", size_bytes=42, status="downloaded"
        )
        self.assertEqual(serialize({"candidate": candidate}), {"candidate": candidate.model_dump()})

    def test_credentials_and_private_links_are_redacted_recursively(self):
        with patch(
            "real_debrid_vault.logging_config.get_settings", return_value=Settings(tmdb_api_key="private-key")
        ):
            result = serialize(
                {
                    "request": {
                        "headers": {"Authorization": "Bearer unknown-token"},
                        "params": {"api_key": "private-key"},
                    },
                    "response": {
                        "access_token": "unknown-token",
                        "files": [{"path": "/Fixture.mkv", "bytes": 42}],
                        "links": ["https://real-debrid.com/d/private"],
                    },
                    "message": "provider rejected private-key",
                    "secret": SecretStr("secret-value"),
                }
            )
        text = json.dumps(result)
        for secret in ("unknown-token", "private-key", "secret-value", "/d/private"):
            self.assertNotIn(secret, text)
        self.assertEqual(result["response"]["files"], [{"path": "/Fixture.mkv", "bytes": 42}])
        self.assertEqual(result["secret"], REDACTED)

    def test_sdk_dataclass_objects_are_complete_and_task_tokens_are_redacted(self):
        @dataclass(frozen=True)
        class Execution:
            task_token: bytes
            workflow_id: str
            attempt: int
            id: UUID

        value = Execution(b"private-task-token", "vault-sync/example", 2, UUID(int=1))
        self.assertEqual(
            serialize(value),
            {"task_token": REDACTED, "workflow_id": value.workflow_id, "attempt": 2, "id": str(value.id)},
        )

    def test_oauth_generic_code_is_secret_but_application_error_code_is_not(self):
        for request in (
            {"client_id": "public", "code": "device-secret"},
            {"grant_type": "device-grant", "code": "refresh-secret"},
        ):
            result = serialize({"request": {"data": request}})
            self.assertEqual(result["request"]["data"]["code"], REDACTED)
        self.assertEqual(serialize({"code": "sync_active"}), {"code": "sync_active"})


class ModelLoggingTests(unittest.IsolatedAsyncioTestCase):
    async def test_actual_model_http_exchange_is_logged_and_hidden_reasoning_is_redacted(self):
        import httpx
        import httpx2
        from real_debrid_vault.identification.agent import create_agent, identify, ollama_model
        from real_debrid_vault.identification.tools import IdentificationContext
        from real_debrid_vault.synchronization.contracts import EntrySnapshot
        from structlog.testing import capture_logs

        async def wire(_transport, request):
            return httpx2.Response(
                200,
                request=request,
                json={
                    "id": "synthetic",
                    "object": "chat.completion",
                    "created": 1,
                    "model": "diagnostic",
                    "choices": [
                        {
                            "index": 0,
                            "finish_reason": "tool_calls",
                            "message": {
                                "role": "assistant",
                                "content": None,
                                "reasoning_content": "hidden-test-marker",
                                "tool_calls": [
                                    {
                                        "id": "synthetic-call",
                                        "type": "function",
                                        "function": {
                                            "name": "report_unresolved",
                                            "arguments": '{"reason":"Multiple works"}',
                                        },
                                    }
                                ],
                            },
                        }
                    ],
                    "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2},
                },
            )

        model = ollama_model("diagnostic", "http://localhost:11434", "synthetic-secret")
        try:
            async with httpx.AsyncClient() as http:
                entry = EntrySnapshot(
                    entry_id=UUID(int=1),
                    connection_id=UUID(int=2),
                    generation=UUID(int=3),
                    source_id="SYNTHETIC",
                    name="Synthetic",
                )
                with (
                    patch.object(httpx2.AsyncHTTPTransport, "handle_async_request", wire),
                    capture_logs() as logs,
                ):
                    result = await identify(
                        create_agent(model), IdentificationContext(http, entry, None), entry.name, 3
                    )
            self.assertEqual(result.outcome, "unresolved")
            events = [item["event"] for item in logs]
            for expected in ["LLM request", "LLM response", "LLM HTTP request", "LLM HTTP response"]:
                self.assertIn(expected, events)
            request = next(item["request"] for item in logs if item["event"] == "LLM HTTP request")
            self.assertIn("messages", request["body"])
            rendered = json.dumps(serialize(logs))
            self.assertNotIn("synthetic-secret", rendered)
            self.assertNotIn("hidden-test-marker", rendered)
        finally:
            await model.client.close()
