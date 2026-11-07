import asyncio
import random
import secrets
import threading
import time
from collections.abc import Generator, Mapping
from contextlib import contextmanager
from datetime import UTC, datetime
from email.utils import parsedate_to_datetime
from typing import Literal, TypedDict, Unpack

import httpx
import httpx2
import structlog
from pydantic import BaseModel, TypeAdapter, ValidationError

from real_debrid_vault.errors import ProviderError
from real_debrid_vault.logging_config import serialize

log = structlog.get_logger(__name__)


class RequestOptions(TypedDict, total=False):
    headers: dict[str, str]
    params: Mapping[str, str | int]
    data: dict[str, str]


async def request(
    client: httpx.AsyncClient,
    provider: str,
    method: Literal["GET", "POST"],
    url: str,
    **kwargs: Unpack[RequestOptions],
) -> httpx.Response:
    try:
        async with asyncio.timeout(15):
            attempts = 3 if method == "GET" else 1
            for attempt in range(attempts):
                try:
                    response = await request_once(client, provider, method, url, **kwargs)
                except ProviderError as exc:
                    log.warning(
                        "Provider connection failed",
                        provider=provider,
                        attempt=attempt + 1,
                        max_attempts=attempts,
                        error=exc,
                    )
                    if attempt == attempts - 1:
                        raise ProviderError(provider) from exc
                else:
                    if response.status_code not in {429, 502, 503, 504} or attempt == attempts - 1:
                        return response
                    log.warning(
                        "Provider retry",
                        provider=provider,
                        attempt=attempt + 1,
                        max_attempts=attempts,
                        response={"status": response.status_code, "headers": dict(response.headers)},
                    )
                    delay = retry_delay(response.headers.get("Retry-After"))
                    if delay is not None:
                        if delay > 5:
                            return response
                        await asyncio.sleep(delay)
                        continue
                await asyncio.sleep(random.uniform(0, 0.4 * 2**attempt))
            raise AssertionError("HTTP retry loop exhausted")
    except TimeoutError as exc:
        log.warning("Provider timeout", provider=provider, error=exc)
        raise ProviderError(provider) from exc


def retry_delay(value: str | None) -> float | None:
    if not value:
        return None
    if value.isascii() and value.isdecimal():
        return float(value)
    try:
        date = parsedate_to_datetime(value)
    except (TypeError, ValueError):
        return None
    if date.tzinfo is None:
        date = date.replace(tzinfo=UTC)
    return max(0, (date.astimezone(UTC) - datetime.now(UTC)).total_seconds())


def decode[T](response: httpx.Response, provider: str, schema: type[T] | TypeAdapter[T]) -> T:
    """Validate the JSON response body using a model or reusable collection adapter."""
    if not response.is_success:
        raise ProviderError(provider, response.status_code)
    try:
        if isinstance(schema, TypeAdapter):
            return schema.validate_json(response.content)
        if issubclass(schema, BaseModel):
            return schema.model_validate_json(response.content)
        raise TypeError("Response schema must be a Pydantic model or TypeAdapter")
    except ValidationError as exc:
        log.warning(
            "Provider response invalid",
            provider=provider,
            error=exc,
            validation=exc.errors(include_url=False, include_input=False, include_context=False),
        )
        raise ProviderError(provider) from exc


class ProviderTransport(httpx.AsyncHTTPTransport):
    def __init__(self) -> None:
        super().__init__(limits=httpx.Limits(max_connections=20), trust_env=False)
        self._limits = {
            "api.real-debrid.com": asyncio.Semaphore(4),
            "api.themoviedb.org": asyncio.Semaphore(5),
            "webservice.fanart.tv": asyncio.Semaphore(5),
        }
        self._rd_start = asyncio.Lock()
        self._rd_next = 0.0

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        limit = self._limits.get(request.url.host)
        if limit is None:
            return await super().handle_async_request(request)
        async with limit:
            if request.url.host == "api.real-debrid.com":
                async with self._rd_start:
                    loop = asyncio.get_running_loop()
                    await asyncio.sleep(max(0, self._rd_next - loop.time()))
                    self._rd_next = loop.time() + 0.3
            response = await super().handle_async_request(request)
            try:
                await response.aread()
            finally:
                await response.aclose()
            return response


@contextmanager
def http_exchange(provider: str, request: dict, *, prefix: str = "Provider") -> Generator[float]:
    # Protect CLI/test callers too, before application logging has been configured.
    request = serialize(request)
    started = time.monotonic()
    with structlog.contextvars.bound_contextvars(http_request_id=secrets.token_hex(8), provider=provider):
        log.info(f"{prefix} request", request=request)
        try:
            yield started
        except Exception as exc:
            log.error(
                f"{prefix} request failed",
                request=request,
                error=serialize(exc),
                duration_ms=round((time.monotonic() - started) * 1000, 1),
            )
            raise


def log_response(
    response: httpx.Response | httpx2.Response, started: float, *, prefix: str = "Provider"
) -> None:
    try:
        body = response.json()
    except ValueError:
        body = response.text
    log.info(
        f"{prefix} response",
        response=serialize({"status": response.status_code, "headers": dict(response.headers), "body": body}),
        duration_ms=round((time.monotonic() - started) * 1000, 1),
    )


async def request_once(
    client: httpx.AsyncClient,
    provider: str,
    method: Literal["GET", "POST"],
    url: str,
    **kwargs: Unpack[RequestOptions],
) -> httpx.Response:
    """One observable transport attempt; Temporal owns retries in the pipeline."""
    try:
        with http_exchange(provider, {"method": method, "url": url, **kwargs}) as started:
            response = await client.request(method, url, **kwargs)
            log_response(response, started)
            return response
    except httpx.RequestError as exc:
        raise ProviderError(provider) from exc


def request_once_sync(
    client: httpx.Client,
    provider: str,
    method: Literal["GET", "POST"],
    url: str,
    **kwargs: Unpack[RequestOptions],
) -> httpx.Response:
    try:
        with http_exchange(provider, {"method": method, "url": url, **kwargs}) as started:
            response = client.request(method, url, **kwargs)
            log_response(response, started)
            return response
    except httpx.RequestError as exc:
        raise ProviderError(provider) from exc


class ScanTransport(httpx.HTTPTransport):
    """Preserve Real-Debrid request pacing for the synchronous scan client."""

    def __init__(self) -> None:
        super().__init__(limits=httpx.Limits(max_connections=4), trust_env=False)
        self._start = threading.Lock()
        self._next = 0.0

    def handle_request(self, request: httpx.Request) -> httpx.Response:
        with self._start:
            time.sleep(max(0, self._next - time.monotonic()))
            self._next = time.monotonic() + 0.3
        return super().handle_request(request)
