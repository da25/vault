"""Real Workflows, Activities and PostgreSQL; providers and the model are synthetic."""

import asyncio
import json
import shutil
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta
from unittest.mock import patch
from uuid import uuid4

from support import DatabaseTestCase  # isort: split

import httpx
from pydantic_ai.messages import ModelRequest, ModelResponse, ToolCallPart, ToolReturnPart
from pydantic_ai.models.function import FunctionModel
from real_debrid_vault.database import engine
from real_debrid_vault.errors import AppError
from real_debrid_vault.identification.agent import create_agent
from real_debrid_vault.synchronization.authorization import Authorization, SyncAuthorization
from real_debrid_vault.synchronization.models import DebridConnection, DebridEntry, EntryMedia, Media
from real_debrid_vault.synchronization.repository import SyncRepository
from real_debrid_vault.temporal.activities import SyncActivities
from real_debrid_vault.temporal.contracts import ExecutionConfig, Outcome, SyncCommand
from real_debrid_vault.temporal.workflows import ConnectionSyncWorkflow, SyncWorkflow
from sqlalchemy import func, select
from sqlalchemy.orm import Session
from temporalio.client import WorkflowFailureError
from temporalio.contrib.pydantic import pydantic_data_converter
from temporalio.testing import WorkflowEnvironment
from temporalio.worker import Worker


class PipelineTests(DatabaseTestCase):
    def test_incremental_sync_recovers_lost_write_ack_without_repeating_identification(self):
        asyncio.run(self.exercise())

    def test_failed_scan_preserves_inventory_and_never_identifies(self):
        asyncio.run(self.exercise(fail_scan=True))

    async def exercise(self, fail_scan=False):
        account = self.account()
        repository = SyncRepository(engine)
        model_names = []
        pages = []

        def upstream(request):
            if request.url.path.endswith("/torrents"):
                page = int(request.url.params["page"])
                pages.append(page)
                status = "downloading" if fail_scan and page == 2 else "downloaded"
                return httpx.Response(
                    200,
                    headers={"X-Total-Count": "2"},
                    json=[
                        {
                            "id": str(page),
                            "filename": "Fixture.2024.1080p" if page == 1 else "Collection",
                            "bytes": 100,
                            "status": status,
                        }
                    ],
                )
            if "/search/movie" in request.url.path:
                return httpx.Response(200, json={"results": [{"id": 20, "title": "Fixture"}]})
            if request.url.path.endswith("/movie/20"):
                return httpx.Response(
                    200,
                    json={
                        "id": 20,
                        "title": "Fixture",
                        "runtime": 90,
                        "release_date": "2024-01-01",
                        "videos": {"results": []},
                    },
                )
            self.fail(f"Unexpected provider request: {request.url.path}")

        async def model(messages, info):
            prompt = json.loads(messages[0].parts[0].content)
            returns = [
                p
                for m in messages
                if isinstance(m, ModelRequest)
                for p in m.parts
                if isinstance(p, ToolReturnPart)
            ]
            if not returns:
                model_names.append(prompt["entry_name"])
                if prompt["entry_name"] == "Collection":
                    return ModelResponse(
                        parts=[ToolCallPart("report_unresolved", {"reason": "Multiple works"})]
                    )
                return ModelResponse(parts=[ToolCallPart("tmdb_search_movie", {"query": "Fixture"})])
            if len(returns) == 1:
                return ModelResponse(parts=[ToolCallPart("tmdb_movie_details", {"movie_id": 20})])
            return ModelResponse(
                parts=[
                    ToolCallPart(
                        "identify_media",
                        {
                            "media_type": "movie",
                            "tmdb_id": 20,
                            "video_resolution": "1080p",
                            "evidence_summary": "Title and release history agree",
                        },
                    )
                ]
            )

        config = ExecutionConfig(
            model="fixture-only",
            page_size=1,
            scan_attempt_seconds=10,
            scan_total_seconds=20,
            scan_heartbeat_seconds=3,
            identification_attempt_seconds=10,
            identification_total_seconds=20,
        )
        env = await WorkflowEnvironment.start_local(
            dev_server_existing_path=shutil.which("temporal"), data_converter=pydantic_data_converter
        )
        try:
            async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as http:
                with (
                    httpx.Client(transport=httpx.MockTransport(upstream)) as scan_http,
                    ThreadPoolExecutor(max_workers=8) as executor,
                ):
                    activities = SyncActivities(
                        repository,
                        SyncAuthorization(engine, scan_http),
                        scan_http,
                        http,
                        create_agent(FunctionModel(model)),
                        config,
                        source_authorization=Authorization(engine, http),
                    )
                    queue = str(uuid4())
                    async with Worker(
                        env.client,
                        task_queue=queue,
                        workflows=[SyncWorkflow, ConnectionSyncWorkflow],
                        activities=activities.registered(),
                        activity_executor=executor,
                        max_cached_workflows=0,
                    ):

                        async def run():
                            return await asyncio.wait_for(
                                env.client.execute_workflow(
                                    SyncWorkflow.run,
                                    SyncCommand(connections=(account,), config=config),
                                    id=f"test-sync/{uuid4()}",
                                    task_queue=queue,
                                    execution_timeout=timedelta(seconds=40),
                                ),
                                35,
                            )

                        original = repository.accept_media
                        lost_ack = False

                        def accept(*args):
                            nonlocal lost_ack
                            result = original(*args)
                            if not lost_ack:
                                lost_ack = True
                                raise AppError(
                                    "database_unavailable", "Synthetic lost acknowledgement", retryable=True
                                )
                            return result

                        if fail_scan:
                            with self.assertRaises(WorkflowFailureError):
                                await run()
                            self.assertEqual(model_names, [])
                            with Session(engine) as session:
                                self.assertEqual(
                                    session.scalar(select(func.count()).select_from(DebridEntry)), 1
                                )
                                self.assertEqual(session.scalar(select(func.count()).select_from(Media)), 0)
                        else:
                            with patch.object(repository, "accept_media", side_effect=accept):
                                self.assertEqual(await run(), Outcome.COMPLETED)
                            self.assertTrue(lost_ack)
                            self.assertEqual(model_names.count("Fixture.2024.1080p"), 1)
                            with Session(engine) as session:
                                ids = tuple(session.scalars(select(DebridEntry.id).order_by(DebridEntry.id)))
                                self.assertEqual(
                                    session.scalar(select(func.count()).select_from(EntryMedia)), 1
                                )
                            self.assertEqual(await run(), Outcome.COMPLETED)
                            self.assertEqual(model_names.count("Fixture.2024.1080p"), 1)
                            self.assertEqual(model_names.count("Collection"), 2)
                            with Session(engine) as session:
                                self.assertEqual(
                                    tuple(session.scalars(select(DebridEntry.id).order_by(DebridEntry.id))),
                                    ids,
                                )
                        with Session(engine) as session:
                            self.assertFalse(
                                session.get(DebridConnection, account.connection_id).writes_allowed
                            )
        finally:
            await env.shutdown()
