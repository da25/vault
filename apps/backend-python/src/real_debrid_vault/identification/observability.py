"""Log complete framework request/response objects, excluding hidden thinking parts."""

import json
import secrets
import time
from dataclasses import replace

import httpx2
import structlog
from pydantic_ai.messages import ModelMessage, ModelMessagesTypeAdapter, ModelResponse, ThinkingPart
from pydantic_ai.models import ModelRequestParameters
from pydantic_ai.models.wrapper import WrapperModel
from pydantic_ai.settings import ModelSettings
from pydantic_core import to_jsonable_python

from real_debrid_vault.providers.http import http_exchange, log_response

log = structlog.get_logger(__name__)


def observable(messages: list[ModelMessage]) -> list[ModelMessage]:
    return [
        replace(message, parts=[part for part in message.parts if not isinstance(part, ThinkingPart)])
        if isinstance(message, ModelResponse)
        else message
        for message in messages
    ]


class ObservedModel(WrapperModel):
    async def request(
        self,
        messages: list[ModelMessage],
        model_settings: ModelSettings | None,
        model_request_parameters: ModelRequestParameters,
    ) -> ModelResponse:
        started = time.monotonic()
        with structlog.contextvars.bound_contextvars(model_request_id=secrets.token_hex(8)):
            log.info(
                "LLM request",
                request={
                    "model": self.model_name,
                    "messages": ModelMessagesTypeAdapter.dump_python(observable(messages), mode="json"),
                    "parameters": to_jsonable_python(model_request_parameters),
                    "settings": model_settings,
                },
            )
            try:
                response = await self.wrapped.request(messages, model_settings, model_request_parameters)
            except Exception as exc:
                log.error(
                    "LLM request failed", error=exc, duration_ms=round((time.monotonic() - started) * 1000, 1)
                )
                raise
            log.info(
                "LLM response",
                response=ModelMessagesTypeAdapter.dump_python(observable([response]), mode="json")[0],
                duration_ms=round((time.monotonic() - started) * 1000, 1),
            )
            return response


class ModelHTTPTransport(httpx2.AsyncHTTPTransport):
    """Observe the actual non-streaming HTTP payload accepted by the model SDK."""

    async def handle_async_request(self, request: httpx2.Request) -> httpx2.Response:
        content = await request.aread()
        try:
            body = json.loads(content)
        except ValueError:
            body = content.decode("utf-8", errors="replace")
        with http_exchange(
            "Ollama",
            {
                "method": request.method,
                "url": str(request.url),
                "headers": dict(request.headers),
                "body": body,
            },
            prefix="LLM HTTP",
        ) as started:
            response = await super().handle_async_request(request)
            try:
                await response.aread()
                log_response(response, started, prefix="LLM HTTP")
            finally:
                await response.aclose()
            return response
