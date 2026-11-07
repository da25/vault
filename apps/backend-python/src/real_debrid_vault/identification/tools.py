"""Validated TMDB and read-only source evidence for one disposable identification attempt."""

import json
from dataclasses import dataclass, field
from importlib.resources import files
from typing import Literal, cast

import httpx
import structlog
from jsonschema import Draft202012Validator
from jsonschema.exceptions import ValidationError
from pydantic import BaseModel, Field, JsonValue
from pydantic_ai import ModelRetry, RunContext, Tool

from real_debrid_vault.config import get_settings
from real_debrid_vault.providers.http import decode, request_once
from real_debrid_vault.providers.tmdb import BASE
from real_debrid_vault.synchronization.authorization import Authorization
from real_debrid_vault.synchronization.contracts import EntrySnapshot

log = structlog.get_logger(__name__)
SearchType = Literal["movie", "tv", "multi"]
OPENAPI = json.loads(files(__package__).joinpath("tmdb-openapi.json").read_text())


class SearchResult(BaseModel):
    id: int = Field(gt=0)
    media_type: Literal["movie", "tv", "person"] | None = None


class SearchResponse(BaseModel):
    results: list[SearchResult]


@dataclass
class IdentificationContext:
    http: httpx.AsyncClient
    entry: EntrySnapshot
    authorization: Authorization
    # Ephemeral evidence for this attempt; never a durable interpretation checkpoint.
    candidates: set[tuple[str, int]] = field(default_factory=set)
    inspected_movies: set[int] = field(default_factory=set)
    searched_without_year: bool = False


def tool_schema(path: str) -> dict:
    operation = OPENAPI["paths"][path]["get"]
    parameters = operation["parameters"]
    return {
        "type": "object",
        "properties": {p["name"]: p["schema"] for p in parameters},
        "required": [p["name"] for p in parameters if p.get("required")],
        "additionalProperties": False,
    }


async def search(
    context: IdentificationContext, kind: SearchType, arguments: dict[str, JsonValue]
) -> dict[str, JsonValue]:
    # Tool.from_schema deliberately skips validation; use the standard validator here before any I/O.
    try:
        Draft202012Validator(tool_schema(f"/3/search/{kind}")).validate(arguments)
    except ValidationError as exc:
        log.warning(
            "TMDB tool arguments invalid", operation={"type": kind, "arguments": arguments}, error=exc
        )
        raise ModelRetry("Arguments must conform to this TMDB operation's JSON Schema") from None
    year_filtered = bool(arguments.get("year") or arguments.get("primary_release_year"))
    if kind == "movie" and year_filtered and not context.searched_without_year:
        log.info("Year-filtered search deferred", operation={"type": kind, "arguments": arguments})
        raise ModelRetry(
            "First search this title without year or primary_release_year. Festival and general-release years can differ. You may refine by year after seeing the broader results."
        )
    key = get_settings().tmdb_api_key.get_secret_value()
    if not key:
        from real_debrid_vault.errors import AppError

        raise AppError("tmdb_unconfigured", "Configure TMDB_API_KEY")
    params = {
        name: str(value).lower() if isinstance(value, bool) else str(value)
        for name, value in arguments.items()
    }
    response = await request_once(
        context.http, "TMDB", "GET", f"{BASE}/search/{kind}", params={"api_key": key, **params}
    )
    validated = decode(response, "TMDB", SearchResponse)
    for candidate in validated.results:
        namespace = candidate.media_type if kind == "multi" else kind
        if namespace in {"movie", "tv"}:
            context.candidates.add((namespace, candidate.id))
    if kind == "multi" or (kind == "movie" and not year_filtered):
        context.searched_without_year = True
    raw = response.json()
    log.info("TMDB search tool completed", operation={"type": kind, "arguments": arguments}, response=raw)
    return raw


def search_tool(kind: SearchType) -> Tool[IdentificationContext]:
    async def execute(
        context: RunContext[IdentificationContext], **arguments: JsonValue
    ) -> dict[str, JsonValue]:
        return await search(context.deps, kind, arguments)

    operation = OPENAPI["paths"][f"/3/search/{kind}"]["get"]
    return Tool.from_schema(
        execute,
        name=f"tmdb_search_{kind}",
        description=operation["description"],
        json_schema=tool_schema(f"/3/search/{kind}"),
        takes_ctx=True,
    )


class MovieIdentity(BaseModel):
    id: int = Field(gt=0)
    title: str = Field(min_length=1)
    runtime: int | None = Field(default=None, ge=0)


async def movie_details(
    context: IdentificationContext, arguments: dict[str, JsonValue]
) -> dict[str, JsonValue]:
    path = "/3/movie/{movie_id}"
    try:
        Draft202012Validator(tool_schema(path)).validate(arguments)
    except ValidationError as exc:
        log.warning("TMDB detail arguments invalid", operation=arguments, error=exc)
        raise ModelRetry("Arguments must conform to the movie-details JSON Schema") from None
    movie_id = cast(int, arguments["movie_id"])
    if ("movie", movie_id) not in context.candidates:
        raise ModelRetry("Search TMDB first, then inspect a returned movie ID")
    key = get_settings().tmdb_api_key.get_secret_value()
    if not key:
        from real_debrid_vault.errors import AppError

        raise AppError("tmdb_unconfigured", "Configure TMDB_API_KEY")
    params = {name: str(value) for name, value in arguments.items() if name != "movie_id"}
    params.setdefault("append_to_response", "release_dates,alternative_titles,credits")
    response = await request_once(
        context.http, "TMDB", "GET", f"{BASE}/movie/{movie_id}", params={"api_key": key, **params}
    )
    identity = decode(response, "TMDB", MovieIdentity)
    if identity.id != movie_id:
        from real_debrid_vault.errors import AppError

        raise AppError("tmdb_identity_mismatch", "TMDB details returned a different identity")
    result: dict[str, JsonValue] = response.json()
    context.inspected_movies.add(movie_id)
    log.info("TMDB movie inspected", operation=arguments, response=result)
    return result


def movie_details_tool() -> Tool[IdentificationContext]:
    async def execute(
        context: RunContext[IdentificationContext], **arguments: JsonValue
    ) -> dict[str, JsonValue]:
        return await movie_details(context.deps, arguments)

    operation = OPENAPI["paths"]["/3/movie/{movie_id}"]["get"]
    return Tool.from_schema(
        execute,
        name="tmdb_movie_details",
        description=operation["description"],
        json_schema=tool_schema("/3/movie/{movie_id}"),
        takes_ctx=True,
    )
