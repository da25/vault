"""Local access policy and request instrumentation; error rendering is separate."""

import ipaddress
import secrets
import time

import structlog
from fastapi import Request
from fastapi_problem.handler import ExceptionHandler
from starlette.datastructures import MutableHeaders
from starlette.exceptions import HTTPException
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from real_debrid_vault.api.errors import response_headers
from real_debrid_vault.config import get_settings

log = structlog.get_logger(__name__)


def check_local_access(request: Request) -> None:
    try:
        local = request.client is not None and ipaddress.ip_address(request.client.host).is_loopback
    except ValueError:
        local = False
    if not local:
        raise HTTPException(403, "Vault is available on this computer only")
    if request.url.hostname not in {"localhost", "127.0.0.1"}:
        raise HTTPException(400, "Invalid host header")
    origin = request.headers.get("origin")
    if origin is not None and origin not in get_settings().browser_origins:
        raise HTTPException(403, "This browser origin cannot access Vault")
    native = request.method in {"GET", "HEAD"} and request.url.path.startswith(
        ("/api/playlist/", "/api/stream/")
    )
    if (
        request.url.path.startswith("/api/")
        and not native
        and request.headers.get("x-vault-client") != "local"
    ):
        raise HTTPException(403, "Use the Vault client to access this API")
    if request.method in {"POST", "PUT", "PATCH", "DELETE"}:
        length = request.headers.get("content-length")
        if length is not None and (
            len(length) > 5 or not length.isascii() or not length.isdecimal() or int(length) > 16_384
        ):
            raise HTTPException(413, "Request is too large")
        if request.headers.get("transfer-encoding"):
            raise HTTPException(411, "Provide a request content length")


class LocalAccessMiddleware:
    def __init__(self, app: ASGIApp, handler: ExceptionHandler):
        self.app = app
        self.handler = handler

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] == "http":
            request = Request(scope)
            try:
                check_local_access(request)
            except HTTPException as exc:
                await self.handler(request, exc)(scope, receive, send)
                return
        await self.app(scope, receive, send)


class RequestContextMiddleware:
    def __init__(self, app: ASGIApp):
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return
        request = Request(scope)
        request.state.request_id = secrets.token_hex(8)
        request.state.build = get_settings().vault_build_revision
        started = time.monotonic()
        response: dict = {"status": 500}

        async def send_response(message: Message) -> None:
            if message["type"] == "http.response.start":
                headers = MutableHeaders(scope=message)
                headers.update(response_headers(request))
                response.update(status=message["status"], headers=dict(headers))
            await send(message)

        try:
            with structlog.contextvars.bound_contextvars(request_id=request.state.request_id):
                await self.app(scope, receive, send_response)
        finally:
            route = scope.get("route")
            log.info(
                "http.request",
                request_id=request.state.request_id,
                request={
                    "method": request.method,
                    "route": getattr(route, "path", None),
                    "path_params": request.path_params,
                    "query": dict(request.query_params),
                    "headers": dict(request.headers),
                },
                response=response,
                duration_ms=round((time.monotonic() - started) * 1000, 1),
            )
