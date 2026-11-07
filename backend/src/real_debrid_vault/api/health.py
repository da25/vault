"""API liveness, database readiness, and independent dependency diagnostics."""

import asyncio
from datetime import UTC, datetime, timedelta
from typing import Literal

import structlog
from fastapi import APIRouter, Response
from pydantic import BaseModel
from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError
from starlette.concurrency import run_in_threadpool
from temporalio.api.enums.v1 import TaskQueueType
from temporalio.api.taskqueue.v1 import TaskQueue
from temporalio.api.workflowservice.v1 import DescribeTaskQueueRequest
from temporalio.service import RPCError

from real_debrid_vault.api.deps import DbSession, ServicesDep
from real_debrid_vault.api.errors import temporal_call
from real_debrid_vault.database import engine
from real_debrid_vault.errors import AppError, database_unavailable
from real_debrid_vault.temporal.client import TEMPORAL_TIMEOUT

router = APIRouter(tags=["health"])
log = structlog.get_logger(__name__)


class ComponentHealth(BaseModel):
    status: Literal["up", "down"]
    detail: str | None = None


class DependencyHealth(BaseModel):
    status: Literal["up", "down"]
    components: dict[str, ComponentHealth]


@router.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok", "scope": "api"}


@router.get("/ready")
def ready(session: DbSession) -> dict[str, str]:
    # Browsing stored media remains available when Temporal or a provider is offline.
    session.execute(text("SELECT 1"))
    return {"status": "ready", "scope": "api_database"}


def database_health() -> ComponentHealth:
    try:
        with engine.connect() as connection:
            connection.execute(text("SELECT 1"))
    except SQLAlchemyError as exc:
        if not database_unavailable(exc):
            raise
        log.warning("Database health check failed", error=exc)
        return ComponentHealth(status="down", detail="PostgreSQL is unavailable")
    return ComponentHealth(status="up")


async def temporal_health(resources: ServicesDep) -> ComponentHealth:
    try:
        with temporal_call():
            async with asyncio.timeout(TEMPORAL_TIMEOUT.total_seconds()):
                serving = await resources.temporal.service_client.check_health(timeout=TEMPORAL_TIMEOUT)
    except (RPCError, AppError) as exc:
        log.warning("Temporal health check failed", error=exc)
        return ComponentHealth(status="down", detail="Temporal is unavailable")
    return ComponentHealth(status="up" if serving else "down")


async def worker_health(resources: ServicesDep) -> ComponentHealth:
    settings = resources.temporal_settings
    try:
        with temporal_call():
            async with asyncio.timeout(TEMPORAL_TIMEOUT.total_seconds()):
                queues = await asyncio.gather(
                    *(
                        resources.temporal.workflow_service.describe_task_queue(
                            DescribeTaskQueueRequest(
                                namespace=settings.namespace,
                                task_queue=TaskQueue(name=settings.task_queue),
                                task_queue_type=kind,
                            ),
                            timeout=TEMPORAL_TIMEOUT,
                        )
                        for kind in (
                            TaskQueueType.TASK_QUEUE_TYPE_WORKFLOW,
                            TaskQueueType.TASK_QUEUE_TYPE_ACTIVITY,
                        )
                    )
                )
    except (RPCError, AppError) as exc:
        log.warning("Worker health check failed", error=exc)
        return ComponentHealth(status="down", detail="Cannot inspect Temporal task queues")
    # DescribeTaskQueue can include recently disconnected pollers. Require a recent
    # poll on both queues; this is an observation, not a guarantee of future execution.
    cutoff = datetime.now(UTC) - timedelta(minutes=2)
    active = all(any(p.last_access_time.ToDatetime(tzinfo=UTC) >= cutoff for p in q.pollers) for q in queues)
    return ComponentHealth(
        status="up" if active else "down",
        detail=None if active else "No recent Workflow and Activity pollers",
    )


@router.get("/health/dependencies", responses={503: {"model": DependencyHealth}})
async def dependencies(resources: ServicesDep, response: Response) -> DependencyHealth:
    async def check_database() -> ComponentHealth:
        try:
            async with asyncio.timeout(TEMPORAL_TIMEOUT.total_seconds()):
                return await run_in_threadpool(database_health)
        except TimeoutError:
            return ComponentHealth(status="down", detail="PostgreSQL health check timed out")

    database, temporal, worker = await asyncio.gather(
        check_database(), temporal_health(resources), worker_health(resources)
    )
    components = {"postgresql": database, "temporal": temporal, "worker": worker}
    status = "up" if all(component.status == "up" for component in components.values()) else "down"
    response.status_code = 200 if status == "up" else 503
    return DependencyHealth(status=status, components=components)
