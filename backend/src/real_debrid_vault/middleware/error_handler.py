"""
middleware/error_handler.py — Global exception → clean JSON response.

Every unhandled exception gets caught here and converted to a consistent
{"error": "...", "error_code": "...", "detail": {...}} body with the correct
HTTP status code. Full tracebacks are logged server-side; clients never see them.
"""
import asyncio

import httpx
import structlog
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from sqlalchemy.exc import OperationalError as SAOperationalError, SQLAlchemyError

from real_debrid_vault.errors import AppError

logger = structlog.get_logger(__name__)


def register_error_handlers(app: FastAPI) -> None:
    """Register all exception handlers on the FastAPI app. Call once at startup."""

    @app.exception_handler(AppError)
    async def app_error_handler(request: Request, exc: AppError) -> JSONResponse:
        if exc.status >= 500:
            logger.error("app_error", error_code=exc.error_code, message=exc.message, detail=exc.detail)
        else:
            logger.warning("app_error", error_code=exc.error_code, message=exc.message)
        return JSONResponse(status_code=exc.status, content=exc.to_dict())

    @app.exception_handler(httpx.TimeoutException)
    async def httpx_timeout_handler(request: Request, exc: httpx.TimeoutException) -> JSONResponse:
        logger.error("upstream_timeout", error=str(exc))
        return JSONResponse(
            status_code=504,
            content={"error": "Upstream service timed out", "error_code": "upstream_timeout"},
        )

    @app.exception_handler(httpx.ConnectError)
    async def httpx_connect_handler(request: Request, exc: httpx.ConnectError) -> JSONResponse:
        logger.error("upstream_unreachable", error=str(exc))
        return JSONResponse(
            status_code=503,
            content={"error": "Upstream service unreachable", "error_code": "upstream_unreachable"},
        )

    @app.exception_handler(httpx.HTTPStatusError)
    async def httpx_status_handler(request: Request, exc: httpx.HTTPStatusError) -> JSONResponse:
        logger.error("upstream_error", status=exc.response.status_code, url=str(exc.request.url))
        return JSONResponse(
            status_code=502,
            content={"error": "Upstream service returned an error", "error_code": "upstream_error",
                     "detail": {"upstream_status": exc.response.status_code}},
        )

    @app.exception_handler(SAOperationalError)
    async def db_operational_handler(request: Request, exc: SAOperationalError) -> JSONResponse:
        logger.error("db_operational_error", error=str(exc), exc_info=True)
        return JSONResponse(
            status_code=503,
            content={"error": "Database temporarily unavailable", "error_code": "db_error"},
        )

    @app.exception_handler(SQLAlchemyError)
    async def db_error_handler(request: Request, exc: SQLAlchemyError) -> JSONResponse:
        logger.error("db_error", error=str(exc), exc_info=True)
        return JSONResponse(
            status_code=500,
            content={"error": "Database error", "error_code": "db_error"},
        )

    @app.exception_handler(asyncio.TimeoutError)
    async def async_timeout_handler(request: Request, exc: asyncio.TimeoutError) -> JSONResponse:
        logger.error("async_timeout")
        return JSONResponse(
            status_code=504,
            content={"error": "Operation timed out", "error_code": "timeout"},
        )

    @app.exception_handler(Exception)
    async def unhandled_handler(request: Request, exc: Exception) -> JSONResponse:
        logger.exception("unhandled_error", exc_type=type(exc).__name__, error=str(exc))
        return JSONResponse(
            status_code=500,
            content={"error": "An unexpected error occurred", "error_code": "internal_error"},
        )
