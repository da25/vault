"""Start, cancel, and inspect the single global Temporal sync."""

import asyncio

import structlog
from fastapi import APIRouter, Response
from starlette.concurrency import run_in_threadpool
from temporalio.client import WorkflowExecutionStatus
from temporalio.common import WorkflowIDConflictPolicy
from temporalio.service import RPCError

from real_debrid_vault.api.deps import ServicesDep
from real_debrid_vault.api.errors import temporal_call
from real_debrid_vault.errors import AppError
from real_debrid_vault.synchronization.contracts import SyncRequest, Value
from real_debrid_vault.temporal.client import TEMPORAL_TIMEOUT, WORKFLOW_ID, execution_config
from real_debrid_vault.temporal.contracts import Outcome, SyncCommand
from real_debrid_vault.temporal.workflows import SyncWorkflow

router = APIRouter(prefix="/api/sync", tags=["sync"])
log = structlog.get_logger(__name__)


class SyncStatus(Value):
    run_id: str
    execution_status: str
    result: Outcome | None = None


@router.post("", status_code=202)
async def start_sync(body: SyncRequest, resources: ServicesDep) -> SyncStatus:
    connections = await run_in_threadpool(resources.repository.connection_specs, body)
    config = await run_in_threadpool(execution_config, resources.temporal_settings.execution_config)
    command = SyncCommand(connections=connections, config=config)
    log.info("Starting Temporal sync", command=command)
    with temporal_call():
        handle = await resources.temporal.start_workflow(
            SyncWorkflow.run,
            command,
            id=WORKFLOW_ID,
            task_queue=resources.temporal_settings.task_queue,
            id_conflict_policy=WorkflowIDConflictPolicy.FAIL,
            rpc_timeout=TEMPORAL_TIMEOUT,
        )
    run_id = handle.result_run_id
    if run_id is None:
        raise AppError("sync_start_unconfirmed", "Temporal did not return an execution reference")
    status = SyncStatus(run_id=run_id, execution_status=WorkflowExecutionStatus.RUNNING.name)
    log.info("Temporal sync started", command=command, execution=status)
    return status


@router.post("/cancel", status_code=202, response_class=Response)
async def cancel_sync(resources: ServicesDep) -> None:
    with temporal_call():
        await resources.temporal.get_workflow_handle(WORKFLOW_ID).cancel(rpc_timeout=TEMPORAL_TIMEOUT)


@router.get("/current")
async def get_sync_status(resources: ServicesDep) -> SyncStatus:
    with temporal_call():
        execution = await resources.temporal.get_workflow_handle(WORKFLOW_ID).describe(
            rpc_timeout=TEMPORAL_TIMEOUT
        )
    if execution.status is None:
        raise AppError("execution_status_unavailable", "Temporal did not return an execution status")
    outcome = None
    if execution.status == WorkflowExecutionStatus.COMPLETED:
        handle = resources.temporal.get_workflow_handle(
            WORKFLOW_ID, run_id=execution.run_id, result_type=Outcome
        )
        try:
            with temporal_call():
                async with asyncio.timeout(TEMPORAL_TIMEOUT.total_seconds()):
                    outcome = await handle.result(follow_runs=False, rpc_timeout=TEMPORAL_TIMEOUT)
        except (RPCError, AppError, ValueError) as exc:
            log.warning("Temporal sync result unavailable", execution=execution, error=exc)
    return SyncStatus(run_id=execution.run_id, execution_status=execution.status.name, result=outcome)
