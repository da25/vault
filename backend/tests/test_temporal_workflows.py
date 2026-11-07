"""Orchestration guarantees against an isolated Temporal service, with fake Activities."""

import asyncio
import shutil
import unittest
from datetime import timedelta
from uuid import UUID, uuid4

from real_debrid_vault.synchronization.contracts import ConnectionSpec, EntryBatch, SyncScope
from real_debrid_vault.temporal.contracts import (
    EntryBatchRequest,
    ExecutionConfig,
    IdentifyEntryCommand,
    Outcome,
    ScanCommand,
    SyncCommand,
)
from real_debrid_vault.temporal.workflows import ConnectionSyncWorkflow, SyncWorkflow
from temporalio import activity
from temporalio.client import WorkflowExecutionStatus, WorkflowFailureError
from temporalio.contrib.pydantic import pydantic_data_converter
from temporalio.exceptions import ApplicationError, is_cancelled_exception
from temporalio.testing import WorkflowEnvironment
from temporalio.worker import Replayer, Worker


class FixtureActivities:
    def __init__(
        self, *, fail_scan=False, retry_scan=False, fail_entry=False, block_entry=False, retry_close=False
    ):
        self.connections = tuple(ConnectionSpec(connection_id=uuid4(), generation=uuid4()) for _ in range(2))
        self.entries = tuple(UUID(int=i) for i in range(1, 8))
        self.scanned = []
        self.identified = []
        self.initializations = []
        self.closed = []
        self.allocations = 0
        self.fail_scan, self.retry_scan, self.fail_entry = fail_scan, retry_scan, fail_entry
        self.block_entry, self.retry_close = block_entry, retry_close
        self.entered = asyncio.Event()

    def command(self):
        return SyncCommand(
            connections=self.connections,
            config=ExecutionConfig(
                model="fixture-only",
                batch_size=2,
                identification_concurrency=2,
                scan_attempt_seconds=5,
                scan_total_seconds=15,
                scan_heartbeat_seconds=2,
                identification_attempt_seconds=5,
                identification_total_seconds=20,
                identification_max_attempts=2,
            ),
        )

    @activity.defn(name="allocate_sync_epoch")
    async def allocate(self) -> int:
        self.allocations += 1
        return 42

    @activity.defn(name="initialize_sync")
    async def initialize(self, command: SyncScope) -> None:
        self.initializations.append(command)

    @activity.defn(name="scan_connection")
    async def scan(self, command: ScanCommand) -> None:
        self.scanned.append((command.connection.connection_id, activity.info().attempt))
        if self.fail_scan and command.connection == self.connections[0]:
            raise ApplicationError("Invalid source status", type="torrent_not_downloaded", non_retryable=True)
        if self.retry_scan and activity.info().attempt == 1:
            raise ApplicationError("Transient scan failure")
        await asyncio.sleep(0.01)

    @activity.defn(name="select_entry_batch")
    async def select(self, command: EntryBatchRequest) -> EntryBatch:
        remaining = [i for i in self.entries if command.after is None or i > command.after]
        ids = tuple(remaining[: command.limit])
        return EntryBatch(
            entry_ids=ids, next_cursor=ids[-1] if ids else command.after, has_more=len(remaining) > len(ids)
        )

    @activity.defn(name="identify_entry")
    async def identify(self, command: IdentifyEntryCommand) -> None:
        self.identified.append(command.entry_id)
        if self.block_entry:
            self.entered.set()
            await asyncio.Event().wait()
        if self.fail_entry and command.entry_id == self.entries[0]:
            raise ApplicationError("Invalid model output", non_retryable=True)

    @activity.defn(name="close_sync")
    async def close(self, epoch: int) -> None:
        self.closed.append(epoch)
        if self.retry_close and len(self.closed) == 1:
            raise ApplicationError("Transient SQL failure")

    def registered(self):
        return [self.allocate, self.initialize, self.scan, self.select, self.identify, self.close]


class WorkflowTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.env = await WorkflowEnvironment.start_local(
            dev_server_existing_path=shutil.which("temporal"),
            data_converter=pydantic_data_converter,
            dev_server_extra_args=["--dynamic-config-value", "limit.historyCount.suggestContinueAsNew=30"],
        )
        self.addAsyncCleanup(self.env.shutdown)

    def worker(self, fixture, queue):
        return Worker(
            self.env.client,
            task_queue=queue,
            workflows=[SyncWorkflow, ConnectionSyncWorkflow],
            activities=fixture.registered(),
            max_cached_workflows=0,
        )

    async def start(self, fixture, queue):
        return await self.env.client.start_workflow(
            SyncWorkflow.run,
            fixture.command(),
            id=f"test-sync/{uuid4()}",
            task_queue=queue,
            execution_timeout=timedelta(seconds=40),
        )

    async def replay(self, handle):
        pending = [(handle.id, handle.first_execution_run_id)]
        seen = set()
        parents = 0
        replayer = Replayer(
            workflows=[SyncWorkflow, ConnectionSyncWorkflow], data_converter=pydantic_data_converter
        )
        while pending:
            workflow_id, run_id = pending.pop()
            if run_id in seen:
                continue
            seen.add(run_id)
            history = await self.env.client.get_workflow_handle(workflow_id, run_id=run_id).fetch_history()
            await replayer.replay_workflow(history)
            parents += workflow_id == handle.id
            for event in history.events:
                if event.HasField("workflow_execution_continued_as_new_event_attributes"):
                    pending.append(
                        (
                            workflow_id,
                            event.workflow_execution_continued_as_new_event_attributes.new_execution_run_id,
                        )
                    )
                if event.HasField("child_workflow_execution_started_event_attributes"):
                    child = event.child_workflow_execution_started_event_attributes.workflow_execution
                    pending.append((child.workflow_id, child.run_id))
        return parents

    async def test_continue_as_new_preserves_cursor_epoch_and_runs_scans_once(self):
        fixture = FixtureActivities()
        queue = str(uuid4())
        async with self.worker(fixture, queue):
            handle = await self.start(fixture, queue)
            self.assertEqual(await asyncio.wait_for(handle.result(), 35), Outcome.COMPLETED)
            parents = await self.replay(handle)
        self.assertGreater(parents, 1)
        self.assertEqual(fixture.allocations, 1)
        self.assertEqual(len(fixture.initializations), 1)
        self.assertEqual(len(fixture.scanned), 2)
        self.assertCountEqual(fixture.identified, fixture.entries)
        self.assertEqual(fixture.closed, [42])

    async def test_failed_scan_waits_for_sibling_and_never_identifies(self):
        fixture = FixtureActivities(fail_scan=True)
        queue = str(uuid4())
        async with self.worker(fixture, queue):
            handle = await self.start(fixture, queue)
            with self.assertRaises(WorkflowFailureError):
                await asyncio.wait_for(handle.result(), 35)
            await self.replay(handle)
        self.assertEqual(len(fixture.scanned), 2)
        self.assertEqual(fixture.identified, [])
        self.assertEqual(fixture.closed, [42])

    async def test_retry_keeps_child_execution_and_cleanup_retries(self):
        fixture = FixtureActivities(retry_scan=True, retry_close=True)
        queue = str(uuid4())
        async with self.worker(fixture, queue):
            handle = await self.start(fixture, queue)
            self.assertEqual(await asyncio.wait_for(handle.result(), 35), Outcome.COMPLETED)
            await self.replay(handle)
        for spec in fixture.connections:
            self.assertEqual([a for c, a in fixture.scanned if c == spec.connection_id], [1, 2])
        self.assertEqual(fixture.closed, [42, 42])

    async def test_entry_failure_survives_continuation_and_does_not_stop_later_entries(self):
        fixture = FixtureActivities(fail_entry=True)
        queue = str(uuid4())
        async with self.worker(fixture, queue):
            handle = await self.start(fixture, queue)
            self.assertEqual(await asyncio.wait_for(handle.result(), 35), Outcome.COMPLETED_WITH_ERRORS)
            self.assertGreater(await self.replay(handle), 1)
        self.assertCountEqual(fixture.identified, fixture.entries)
        self.assertEqual(fixture.closed, [42])

    async def test_cancelled_activity_propagates_cancellation_and_closes_permission(self):
        fixture = FixtureActivities(block_entry=True)
        queue = str(uuid4())
        async with self.worker(fixture, queue):
            handle = await self.start(fixture, queue)
            await asyncio.wait_for(fixture.entered.wait(), 15)
            await handle.cancel()
            with self.assertRaises(WorkflowFailureError) as caught:
                await asyncio.wait_for(handle.result(), 15)
            self.assertTrue(is_cancelled_exception(caught.exception.cause))
            self.assertEqual((await handle.describe()).status, WorkflowExecutionStatus.CANCELED)
            await self.replay(handle)
        self.assertEqual(fixture.closed, [42])

    async def test_worker_replacement_resumes_history_without_rescanning(self):
        fixture = FixtureActivities(block_entry=True)
        queue = str(uuid4())
        async with self.worker(fixture, queue):
            handle = await self.start(fixture, queue)
            await asyncio.wait_for(fixture.entered.wait(), 15)
        fixture.block_entry = False
        async with self.worker(fixture, queue):
            self.assertEqual(await asyncio.wait_for(handle.result(), 30), Outcome.COMPLETED)
            await self.replay(handle)
        self.assertEqual(fixture.allocations, 1)
        self.assertEqual(len(fixture.scanned), 2)
        self.assertEqual(set(fixture.identified), set(fixture.entries))
        self.assertEqual(fixture.closed, [42])
