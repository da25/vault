"""
middleware/request_logging.py — log every HTTP request/response with full bodies.

Logs:
  - method, path, query params, client IP
  - full request body (mutations: POST/PUT/PATCH/DELETE)
  - full response body (mutations)
  - status code, elapsed ms
  - request_id bound into structlog contextvars (available to all log calls
    made during that request, including inside route handlers and services)
"""
import time

import structlog
from starlette.middleware.base import BaseHTTPMiddleware, RequestResponseEndpoint
from starlette.requests import Request
from starlette.responses import Response

from real_debrid_vault.logging_config import generate_request_id

logger = structlog.get_logger(__name__)

_MAX_BODY = 64 * 1024   # 64 KB — truncate beyond this
_MUTATIONS = {"POST", "PUT", "PATCH", "DELETE"}


def _decode_body(raw: bytes) -> str:
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError:
        return f"<binary {len(raw)} bytes>"
    if len(raw) > _MAX_BODY:
        return text[:_MAX_BODY] + f"\n…truncated ({len(raw) - _MAX_BODY} bytes omitted)"
    return text


class RequestLoggingMiddleware(BaseHTTPMiddleware):
    async def dispatch(self, request: Request, call_next: RequestResponseEndpoint) -> Response:
        request_id = generate_request_id()
        structlog.contextvars.clear_contextvars()
        structlog.contextvars.bind_contextvars(
            request_id=request_id,
            method=request.method,
            path=request.url.path,
        )

        is_mutation = request.method in _MUTATIONS

        # ── log request ───────────────────────────────────────────────────────
        req_kwargs: dict = {
            "client": request.client.host if request.client else None,
            "query": dict(request.query_params),
            "headers": dict(request.headers),
        }
        if is_mutation:
            content_type = request.headers.get("content-type", "")
            if "multipart" in content_type:
                req_kwargs["body"] = f"<multipart {content_type}>"
            else:
                raw = await request.body()
                req_kwargs["body"] = _decode_body(raw) if raw else None

        logger.info("request.received", **req_kwargs)

        start = time.perf_counter()
        response = await call_next(request)
        elapsed_ms = round((time.perf_counter() - start) * 1000, 1)

        # ── log response body for mutations ───────────────────────────────────
        resp_kwargs: dict = {
            "status": response.status_code,
            "elapsed_ms": elapsed_ms,
        }
        if is_mutation and hasattr(response, "body_iterator"):
            chunks: list[bytes] = []
            async for chunk in response.body_iterator:
                chunks.append(chunk if isinstance(chunk, bytes) else chunk.encode())
            body_bytes = b"".join(chunks)
            resp_kwargs["body"] = _decode_body(body_bytes) if body_bytes else None

            async def _replay():
                yield body_bytes

            response.body_iterator = _replay()

        logger.info("request.completed", **resp_kwargs)

        response.headers["X-Request-ID"] = request_id
        return response
