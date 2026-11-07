"""Translate application and SDK failures at the HTTP boundary."""

from collections.abc import Generator
from contextlib import contextmanager
from http import HTTPStatus

import structlog
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi_problem.error import Problem
from fastapi_problem.handler import ExceptionHandler, add_exception_handler, new_exception_handler
from sqlalchemy.exc import SQLAlchemyError
from starlette.exceptions import HTTPException
from starlette.responses import Response
from temporalio.exceptions import WorkflowAlreadyStartedError
from temporalio.service import RPCError, RPCStatusCode

from real_debrid_vault.errors import AppError, ProviderError, database_unavailable

log = structlog.get_logger(__name__)

# HTTP policy lives here; application services and Temporal Activities do not use status codes.
HTTP_STATUS = {
    **dict.fromkeys(("connection_not_found", "invalid_ticket", "unavailable_entry", "no_video"), 404),
    **dict.fromkeys(
        (
            "connection_changed",
            "reconnect_required",
            "ambiguous_files",
            "file_unavailable",
            "torrent_not_downloaded",
            "stale_sync",
            "sync_closed",
            "stale_scan",
            "invalid_scan",
            "history_incomplete",
            "sync_not_terminal",
        ),
        409,
    ),
    "too_many_attempts": 429,
    "tmdb_identity_mismatch": 502,
    **dict.fromkeys(
        (
            "model_unconfigured",
            "tmdb_unconfigured",
            "incomplete_snapshot",
            "iina_launch_failed",
            "temporal_unavailable",
            "execution_status_unavailable",
            "sync_start_unconfirmed",
        ),
        503,
    ),
    "execution_config_invalid": 503,
}


@contextmanager
def temporal_call() -> Generator[None]:
    """Adapt the SDK's untyped lazy-connect failure; leave other RuntimeErrors as defects."""
    try:
        yield
    except TimeoutError as exc:
        raise AppError("temporal_unavailable", "Temporal is temporarily unavailable", retryable=True) from exc
    except RuntimeError as exc:
        # SDK Core exposes connection establishment failures as RuntimeError, before
        # an RPC exists. Ordinary RPC failures have the public RPCError type.
        if not str(exc).startswith("Failed client connect:"):
            raise
        raise AppError("temporal_unavailable", "Temporal is temporarily unavailable", retryable=True) from exc


def problem(status: int, code: str, detail: str) -> Problem:
    return Problem(title=HTTPStatus(status).phrase, status=status, type_=code, detail=detail, code=code)


def application_problem(_handler: ExceptionHandler, request: Request, exc: AppError) -> Problem:
    status = (
        (503 if exc.retryable else 502) if isinstance(exc, ProviderError) else HTTP_STATUS.get(exc.code, 500)
    )
    if exc.code == "temporal_unavailable" and request.method == "POST" and request.url.path == "/api/sync":
        return start_unconfirmed()
    if status == 500:
        return problem(500, "internal_error", "An unexpected error occurred")
    return problem(status, exc.code, str(exc))


def database_problem(_handler: ExceptionHandler, _request: Request, exc: SQLAlchemyError) -> Problem:
    if database_unavailable(exc):
        return problem(503, "database_unavailable", "The database is temporarily unavailable")
    # A constraint violation is not automatically a user conflict. Expected conflicts must
    # be recognized by the operation that knows what the constraint represents.
    return problem(500, "internal_error", "An unexpected error occurred")


def start_unconfirmed() -> Problem:
    return problem(
        503,
        "sync_start_unconfirmed",
        "Temporal could not confirm the start. Check the current sync before retrying.",
    )


def temporal_problem(_handler: ExceptionHandler, request: Request, exc: RPCError) -> Problem:
    if exc.status == RPCStatusCode.NOT_FOUND:
        if request.method == "POST" and request.url.path == "/api/sync":
            return problem(503, "temporal_namespace_unavailable", "Check the configured Temporal namespace")
        if request.url.path == "/api/sync/cancel":
            return problem(404, "sync_not_running", "No sync is running")
        return problem(404, "sync_not_found", "No retained sync execution is available")
    if exc.status == RPCStatusCode.FAILED_PRECONDITION and request.url.path == "/api/sync/cancel":
        return problem(409, "sync_not_running", "The sync can no longer be cancelled")
    if exc.status == RPCStatusCode.ALREADY_EXISTS:
        return problem(409, "sync_active", "A sync is already running")
    if exc.status in {
        RPCStatusCode.UNAVAILABLE,
        RPCStatusCode.DEADLINE_EXCEEDED,
        RPCStatusCode.RESOURCE_EXHAUSTED,
        RPCStatusCode.CANCELLED,
    }:
        if request.method == "POST" and request.url.path == "/api/sync":
            return start_unconfirmed()
        return problem(503, "temporal_unavailable", "Temporal is temporarily unavailable")
    return problem(500, "internal_error", "An unexpected error occurred")


def already_running(
    _handler: ExceptionHandler, _request: Request, _exc: WorkflowAlreadyStartedError
) -> Problem:
    return problem(409, "sync_active", "A sync is already running")


def validation_problem(_handler: ExceptionHandler, _request: Request, exc: RequestValidationError) -> Problem:
    # Keep useful field errors, without echoing submitted credentials, input values, or ctx.
    errors = [{key: issue[key] for key in ("loc", "msg", "type")} for issue in exc.errors()]
    return Problem(
        title="Invalid request",
        type_="invalid_request",
        status=422,
        detail="Correct the indicated request fields.",
        code="invalid_request",
        errors=errors,
    )


def log_failure(request: Request, exc: Exception) -> None:
    if not isinstance(exc, (HTTPException, RequestValidationError)):
        report = (
            log.warning if isinstance(exc, (AppError, RPCError, WorkflowAlreadyStartedError)) else log.error
        )
        report("API operation failed", request_id=request.state.request_id, error=exc)


def response_headers(request: Request) -> dict[str, str]:
    return {
        "Cache-Control": "no-store",
        "X-Request-ID": request.state.request_id,
        "X-Vault-Build": request.state.build,
        "X-Content-Type-Options": "nosniff",
    }


def finish_problem(content: dict, request: Request, response: Response) -> tuple[dict, Response]:
    if content["type"] == "urn:vault:problem:unhandled-exception":
        content.update(
            type="urn:vault:problem:internal_error",
            title="Internal Server Error",
            detail="An unexpected error occurred",
            code="internal_error",
        )
    content["instance"] = f"urn:vault:request:{request.state.request_id}"
    response.headers.update(response_headers(request))
    return content, JSONResponse(content, status_code=response.status_code, headers=dict(response.headers))


def install_error_handlers(app: FastAPI) -> ExceptionHandler:
    handler = new_exception_handler(
        handlers={
            AppError: application_problem,
            SQLAlchemyError: database_problem,
            RPCError: temporal_problem,
            WorkflowAlreadyStartedError: already_running,
        },
        request_validation_handler=validation_problem,
        pre_hooks=[log_failure],
        post_hooks=[finish_problem],
        documentation_uri_template="urn:vault:problem:{type}",
        strict_rfc9457=True,
    )
    add_exception_handler(app, handler)
    # Register known failures inside Starlette's ExceptionMiddleware, rather than its
    # outer unexpected-error handler (which re-raises after sending the response).
    for exception in (AppError, SQLAlchemyError, RPCError, WorkflowAlreadyStartedError):
        app.add_exception_handler(exception, handler)
    return handler
