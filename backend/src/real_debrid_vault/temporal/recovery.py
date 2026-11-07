"""Explicit cleanup of one verified terminal Temporal chain; never target latest by accident."""

from starlette.concurrency import run_in_threadpool
from temporalio.client import Client, WorkflowExecutionStatus

from real_debrid_vault.errors import AppError
from real_debrid_vault.synchronization.repository import SyncRepository
from real_debrid_vault.temporal.client import WORKFLOW_ID


async def recover_terminal(client: Client, repository: SyncRepository, run_id: str) -> None:
    while True:
        handle = client.get_workflow_handle(WORKFLOW_ID, run_id=run_id)
        description = await handle.describe()
        if description.status == WorkflowExecutionStatus.CONTINUED_AS_NEW:
            history = await handle.fetch_history()
            run_id = history.events[
                -1
            ].workflow_execution_continued_as_new_event_attributes.new_execution_run_id
            if not run_id:
                raise AppError("history_incomplete", "Cannot resolve this sync's continuation")
            continue
        if description.status not in {
            WorkflowExecutionStatus.COMPLETED,
            WorkflowExecutionStatus.FAILED,
            WorkflowExecutionStatus.CANCELED,
            WorkflowExecutionStatus.TERMINATED,
            WorkflowExecutionStatus.TIMED_OUT,
        }:
            raise AppError("sync_not_terminal", "Temporal has not confirmed this sync is terminal")
        epoch = await description.memo_value("sync_epoch", None, type_hint=int)
        if epoch is None:
            # The Workflow publishes the epoch before authorizing any database mutation.
            return
        await run_in_threadpool(repository.close_sync, epoch)
        return
