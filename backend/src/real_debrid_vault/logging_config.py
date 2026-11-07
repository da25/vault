"""Render complete structured objects and redact secrets before either renderer."""

import logging
import secrets
import time
from collections.abc import Mapping, MutableMapping
from dataclasses import fields, is_dataclass
from datetime import date, datetime, timedelta
from enum import Enum
from traceback import extract_tb
from typing import Any
from urllib.parse import urlsplit
from uuid import UUID

import structlog
from pydantic import BaseModel, SecretBytes, SecretStr, ValidationError

from real_debrid_vault.config import get_settings

REDACTED = "[redacted]"
SENSITIVE = {
    "authorization",
    "credentials",
    "proxy_authorization",
    "cookie",
    "set_cookie",
    "password",
    "token",
    "ticket",
    "access_token",
    "refresh_token",
    "api_key",
    "client_secret",
    "device_code",
    "user_code",
    "verification_url",
    "verification_uri",
    "links",
    "link",
    "download",
    "reasoning",
    "reasoning_content",
    "thinking",
}


def serialize(value: Any, key: str = "") -> Any:
    """Keep object structure; replace credentials and private links at any depth."""
    if key.casefold().replace("-", "_") in SENSITIVE or key.casefold().endswith(
        ("_api_key", "_token", "_secret")
    ):
        return [REDACTED for _ in value] if isinstance(value, (list, tuple)) else REDACTED
    if isinstance(value, (SecretStr, SecretBytes)):
        return REDACTED
    if isinstance(value, BaseModel):
        return serialize(value.model_dump(mode="python"))
    if isinstance(value, BaseException):
        return serialize(exception_object(value, set()))
    if is_dataclass(value) and not isinstance(value, type):
        return {field.name: serialize(getattr(value, field.name), field.name) for field in fields(value)}
    if isinstance(value, Mapping):
        # OAuth calls use the generic name "code" for device/refresh credentials.
        # Preserve business error codes, but redact this protocol-specific credential field.
        oauth_code = "code" in value and ("client_id" in value or "grant_type" in value)
        return {
            str(name): REDACTED if oauth_code and name == "code" else serialize(item, str(name))
            for name, item in value.items()
        }
    if isinstance(value, (list, tuple, set)):
        return [serialize(item) for item in value]
    if isinstance(value, (datetime, date)):
        return value.isoformat()
    if isinstance(value, timedelta):
        return {"seconds": value.total_seconds()}
    if isinstance(value, UUID):
        return str(value)
    if isinstance(value, Enum):
        return serialize(value.value)
    if isinstance(value, str):
        settings = get_settings()
        for secret in (
            settings.rd_api_token,
            settings.ollama_api_key,
            settings.tmdb_api_key,
            settings.fanart_api_key,
        ):
            text = secret.get_secret_value()
            if text:
                value = value.replace(text, REDACTED)
        if value.startswith(("https://", "http://")):
            try:
                url = urlsplit(value)
            except ValueError:
                return REDACTED
            if (
                url.username
                or url.password
                or url.query
                or url.hostname in {"real-debrid.com", "my.real-debrid.com"}
            ):
                return f"{url.scheme}://{url.hostname}/{REDACTED}"
        return value
    if value is None or isinstance(value, (bool, int, float)):
        return value
    # Keep renderers free of lazy imports while a replay-safe Workflow logger runs.
    return repr(value)


def exception_object(value: BaseException, seen: set[int]) -> dict[str, Any]:
    if id(value) in seen:
        return {"type": type(value).__name__, "message": "[exception cycle]"}
    seen.add(id(value))
    result = {
        "type": type(value).__name__,
        "message": str(value),
        "traceback": [
            {"filename": f.filename, "lineno": f.lineno, "function": f.name}
            for f in extract_tb(value.__traceback__)
        ],
        **{
            name: getattr(value, name)
            for name in (
                "status",
                "status_code",
                "code",
                "upstream_status",
                "retryable",
                "errno",
                "strerror",
                "model_name",
                "body",
            )
            if hasattr(value, name)
        },
    }
    if isinstance(value, ValidationError):
        result["message"] = f"{value.title}: {value.error_count()} validation errors"
        result["validation"] = value.errors(include_input=False, include_context=False, include_url=False)
    cause = value.__cause__ or (None if value.__suppress_context__ else value.__context__)
    if cause is not None:
        result["cause"] = exception_object(cause, seen)
    if isinstance(value, BaseExceptionGroup):
        result["exceptions"] = [exception_object(e, seen) for e in value.exceptions]
    return result


def serialize_event(_logger: Any, _method: str, event: MutableMapping[str, Any]) -> dict[str, Any]:
    return {key: serialize(value, key) for key, value in event.items()}


def standard_exception(
    _logger: Any, _method: str, event: MutableMapping[str, Any]
) -> MutableMapping[str, Any]:
    info = event.pop("exc_info", None)
    if isinstance(info, tuple) and isinstance(info[1], BaseException):
        event["error"] = info[1]
    return event


def configure_logging() -> None:
    renderer = (
        structlog.processors.JSONRenderer()
        if get_settings().log_format == "json"
        else structlog.dev.ConsoleRenderer(colors=False)
    )
    common = [
        structlog.contextvars.merge_contextvars,
        structlog.processors.add_log_level,
        structlog.processors.TimeStamper(fmt="iso"),
    ]
    structlog.configure(
        processors=[
            *common,
            structlog.processors.CallsiteParameterAdder(
                {
                    structlog.processors.CallsiteParameter.FILENAME,
                    structlog.processors.CallsiteParameter.LINENO,
                    structlog.processors.CallsiteParameter.FUNC_NAME,
                }
            ),
            serialize_event,
            renderer,
        ]
    )
    handler = logging.StreamHandler()
    handler.setFormatter(
        structlog.stdlib.ProcessorFormatter(
            foreign_pre_chain=[
                *common,
                structlog.stdlib.add_logger_name,
                structlog.stdlib.ExtraAdder(),
                standard_exception,
            ],
            processors=[
                structlog.stdlib.ProcessorFormatter.remove_processors_meta,
                serialize_event,
                renderer,
            ],
        )
    )
    logging.basicConfig(level=logging.INFO, handlers=[handler], force=True)
    for name in ("httpx", "httpx2", "httpcore", "hpack", "watchfiles", "openai"):
        logging.getLogger(name).setLevel(logging.WARNING)


def configure_sql_logging(engine: Any) -> None:
    """Use SQLAlchemy's public execution events; never include bound parameters."""
    if not get_settings().sql_logging:
        return
    from sqlalchemy import event

    log = structlog.get_logger(__name__)

    @event.listens_for(engine, "before_cursor_execute")
    def before(connection, _cursor, statement, _parameters, _context, executemany):
        exchange = {
            "id": secrets.token_hex(8),
            "statement": statement,
            "executemany": executemany,
            "parameters": "[hidden]",
        }
        connection.info["vault_sql"] = (time.monotonic(), exchange)
        log.info("SQL execution started", sql=exchange)

    @event.listens_for(engine, "after_cursor_execute")
    def after(connection, cursor, _statement, _parameters, _context, _executemany):
        started, exchange = connection.info.pop("vault_sql")
        log.info(
            "SQL execution completed",
            sql=exchange,
            response={"rowcount": cursor.rowcount},
            duration_ms=round((time.monotonic() - started) * 1000, 1),
        )

    @event.listens_for(engine, "handle_error")
    def failed(context):
        exchange = context.connection.info.pop("vault_sql", None) if context.connection else None
        log.error(
            "SQL execution failed",
            sql=exchange[1] if exchange else None,
            error=context.original_exception,
            duration_ms=round((time.monotonic() - exchange[0]) * 1000, 1) if exchange else None,
        )

    for event_name in ("begin", "commit", "rollback"):

        def transaction(connection, phase=event_name):
            log.info("SQL transaction", transaction={"phase": phase})

        event.listen(engine, event_name, transaction)
