"""Deterministic orchestration; PostgreSQL fences every automatic library mutation."""

import asyncio
from datetime import timedelta
from uuid import UUID

from temporalio import workflow
from temporalio.common import RetryPolicy
from temporalio.exceptions import ActivityError, FailureError, is_cancelled_exception

with workflow.unsafe.imports_passed_through():
    from real_debrid_vault.synchronization.contracts import EntryBatch, SyncScope
    from real_debrid_vault.temporal.contracts import (
        EntryBatchRequest,
        IdentifyEntryCommand,
        Outcome,
        ScanCommand,
        SyncCommand,
        SyncContinuation,
    )

SHORT_TIMEOUT = timedelta(seconds=45)
SHORT_RETRY = RetryPolicy(maximum_attempts=5)
CLEANUP_RETRY = RetryPolicy(maximum_attempts=0, maximum_interval=timedelta(seconds=30))


@workflow.defn
class ConnectionSyncWorkflow:
    @workflow.run
    async def run(self, command: ScanCommand) -> None:
        workflow.logger.info("Connection sync started", extra={"command": command})
        policy = command.config
        await workflow.execute_activity(
            "scan_connection",
            command,
            activity_id="scan-connection",
            start_to_close_timeout=timedelta(seconds=policy.scan_attempt_seconds),
            schedule_to_close_timeout=timedelta(seconds=policy.scan_total_seconds),
            heartbeat_timeout=timedelta(seconds=policy.scan_heartbeat_seconds),
            retry_policy=RetryPolicy(maximum_attempts=policy.scan_max_attempts),
            cancellation_type=workflow.ActivityCancellationType.WAIT_CANCELLATION_COMPLETED,
        )
        workflow.logger.info("Connection sync completed", extra={"command": command})


@workflow.defn
class SyncWorkflow:
    def __init__(self) -> None:
        self._epoch: int | None = None
        self._cursor: UUID | None = None
        self._has_identification_errors = False

    async def _scans(self, command: SyncCommand, epoch: int) -> None:
        connections = sorted(command.connections, key=lambda spec: spec.connection_id)
        for offset in range(0, len(connections), command.config.connection_concurrency):
            batch = connections[offset : offset + command.config.connection_concurrency]
            outcomes = await asyncio.gather(
                *(
                    workflow.execute_child_workflow(
                        ConnectionSyncWorkflow.run,
                        ScanCommand(connection=spec, sync_epoch=epoch, config=command.config),
                        id=f"vault-connection-sync/{epoch}/{spec.connection_id}",
                        parent_close_policy=workflow.ParentClosePolicy.REQUEST_CANCEL,
                        cancellation_type=workflow.ChildWorkflowCancellationType.WAIT_CANCELLATION_COMPLETED,
                        retry_policy=RetryPolicy(maximum_attempts=1),
                    )
                    for spec in batch
                ),
                return_exceptions=True,
            )
            for outcome in outcomes:
                if isinstance(outcome, BaseException):
                    raise outcome

    async def _identify(self, command: SyncCommand, epoch: int, entry_id: UUID) -> None:
        policy = command.config
        try:
            await workflow.execute_activity(
                "identify_entry",
                IdentifyEntryCommand(
                    connections=command.connections, sync_epoch=epoch, entry_id=entry_id, config=policy
                ),
                activity_id=f"identify-entry/{entry_id}",
                start_to_close_timeout=timedelta(seconds=policy.identification_attempt_seconds),
                schedule_to_close_timeout=timedelta(seconds=policy.identification_total_seconds),
                retry_policy=RetryPolicy(maximum_attempts=policy.identification_max_attempts),
                cancellation_type=workflow.ActivityCancellationType.WAIT_CANCELLATION_COMPLETED,
            )
        except ActivityError as exc:
            if is_cancelled_exception(exc):
                raise
            workflow.logger.error("Entry Activity exhausted", extra={"entry_id": entry_id, "error": exc})
            self._has_identification_errors = True

    async def _close(self) -> None:
        if self._epoch is None:
            return
        await workflow.execute_activity(
            "close_sync",
            self._epoch,
            start_to_close_timeout=SHORT_TIMEOUT,
            retry_policy=CLEANUP_RETRY,
            cancellation_type=workflow.ActivityCancellationType.WAIT_CANCELLATION_COMPLETED,
        )

    @workflow.run
    async def run(self, command: SyncCommand) -> Outcome:
        workflow.logger.info("Sync Workflow started", extra={"command": command})
        try:
            if command.continuation is None:
                self._epoch = await workflow.execute_activity(
                    "allocate_sync_epoch",
                    result_type=int,
                    start_to_close_timeout=SHORT_TIMEOUT,
                    retry_policy=SHORT_RETRY,
                )
                # Native metadata makes terminal recovery independent of custom SQL job records.
                workflow.upsert_memo({"sync_epoch": self._epoch})
                await workflow.execute_activity(
                    "initialize_sync",
                    SyncScope(connections=command.connections, sync_epoch=self._epoch),
                    start_to_close_timeout=SHORT_TIMEOUT,
                    retry_policy=SHORT_RETRY,
                )
                workflow.logger.info("Sync phase", extra={"phase": "scan", "sync_epoch": self._epoch})
                await self._scans(command, self._epoch)
            else:
                self._epoch = command.continuation.sync_epoch
                self._cursor = command.continuation.cursor
                self._has_identification_errors = command.continuation.has_identification_errors
            epoch = self._epoch
            workflow.logger.info("Sync phase", extra={"phase": "identification", "sync_epoch": epoch})
            while True:
                batch = await workflow.execute_activity(
                    "select_entry_batch",
                    EntryBatchRequest(
                        connection_ids=tuple(spec.connection_id for spec in command.connections),
                        after=self._cursor,
                        limit=command.config.batch_size,
                    ),
                    result_type=EntryBatch,
                    start_to_close_timeout=SHORT_TIMEOUT,
                    retry_policy=SHORT_RETRY,
                )
                for offset in range(0, len(batch.entry_ids), command.config.identification_concurrency):
                    ids = batch.entry_ids[offset : offset + command.config.identification_concurrency]
                    await asyncio.gather(*(self._identify(command, epoch, entry_id) for entry_id in ids))
                self._cursor = batch.next_cursor
                if not batch.has_more:
                    break
                if workflow.info().is_continue_as_new_suggested():
                    if self._cursor is None:
                        raise AssertionError("A nonempty identification batch requires a cursor")
                    workflow.logger.info(
                        "Sync continuing as new", extra={"sync_epoch": epoch, "cursor": self._cursor}
                    )
                    workflow.continue_as_new(
                        SyncCommand(
                            connections=command.connections,
                            config=command.config,
                            continuation=SyncContinuation(
                                sync_epoch=epoch,
                                cursor=self._cursor,
                                has_identification_errors=self._has_identification_errors,
                            ),
                        ),
                        memo={"sync_epoch": epoch},
                    )
            await self._close()
            result = Outcome.COMPLETED_WITH_ERRORS if self._has_identification_errors else Outcome.COMPLETED
            workflow.logger.info("Sync Workflow completed", extra={"result": result})
            return result
        except workflow.ContinueAsNewError:
            raise
        except asyncio.CancelledError:
            workflow.logger.info("Sync Workflow cancelled", extra={"sync_epoch": self._epoch})
            await asyncio.shield(self._close())
            raise
        except FailureError as exc:
            workflow.logger.error("Sync Workflow failed", extra={"error": exc})
            await asyncio.shield(self._close())
            if is_cancelled_exception(exc):
                raise asyncio.CancelledError from None
            raise
