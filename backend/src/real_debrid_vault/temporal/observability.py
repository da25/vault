"""Temporal's native Activity interceptor supplies attempt-level lifecycle diagnostics."""

import asyncio
import time
from typing import Any

import structlog
from temporalio import activity
from temporalio.exceptions import is_cancelled_exception
from temporalio.worker import ActivityInboundInterceptor, ExecuteActivityInput, Interceptor

log = structlog.get_logger(__name__)


class ActivityLogging(ActivityInboundInterceptor):
    async def execute_activity(self, input: ExecuteActivityInput) -> Any:
        started = time.monotonic()
        with structlog.contextvars.bound_contextvars(execution=activity.info()):
            log.info("Temporal Activity started", request={"arguments": input.args})
            try:
                result = await self.next.execute_activity(input)
            except BaseException as exc:
                cancelled = isinstance(exc, asyncio.CancelledError) or is_cancelled_exception(exc)
                log.warning(
                    "Temporal Activity cancelled" if cancelled else "Temporal Activity failed",
                    error=exc,
                    duration_ms=round((time.monotonic() - started) * 1000, 1),
                )
                raise
            log.info(
                "Temporal Activity completed",
                result=result,
                duration_ms=round((time.monotonic() - started) * 1000, 1),
            )
            return result


class LoggingInterceptor(Interceptor):
    def intercept_activity(self, next: ActivityInboundInterceptor) -> ActivityInboundInterceptor:
        return ActivityLogging(next)
