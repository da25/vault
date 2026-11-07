import json
import os
import unittest
from types import SimpleNamespace
from unittest.mock import patch
from uuid import uuid4

import httpx
from pydantic_ai.exceptions import UnexpectedModelBehavior
from pydantic_ai.messages import ModelRequest, ModelResponse, ThinkingPart, ToolCallPart, ToolReturnPart
from pydantic_ai.models.function import FunctionModel
from real_debrid_vault.config import get_settings
from real_debrid_vault.errors import AppError, ProviderError
from real_debrid_vault.identification.agent import IdentifiedCandidate, Unresolved, create_agent, identify
from real_debrid_vault.identification.service import fetch_media_details
from real_debrid_vault.identification.source import source_details
from real_debrid_vault.identification.tools import IdentificationContext, movie_details, search
from real_debrid_vault.providers.real_debrid import TorrentInfo
from real_debrid_vault.synchronization.contracts import EntrySnapshot


class IdentificationTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        environment = patch.dict(
            os.environ,
            {"TMDB_API_KEY": "fixture-tmdb", "FANART_API_KEY": "", "OLLAMA_API_KEY": "", "RD_API_TOKEN": ""},
        )
        environment.start()
        self.addCleanup(environment.stop)
        get_settings.cache_clear()
        self.addCleanup(get_settings.cache_clear)

    def context(self, http):
        entry = EntrySnapshot(
            entry_id=uuid4(),
            connection_id=uuid4(),
            generation=uuid4(),
            source_id="SYNTHETIC",
            name="狂野时代",
        )
        return IdentificationContext(http, entry, None)

    async def test_search_then_details_before_accepting_identity_preserves_unicode(self):
        requests = []

        def respond(request):
            requests.append(request)
            if "/search/" in request.url.path:
                return httpx.Response(200, json={"results": [{"id": 42, "title": "Fixture movie"}]})
            return httpx.Response(200, json={"id": 42, "title": "Fixture movie", "runtime": 90})

        async def scripted(messages, info):
            returned = [
                p
                for m in messages
                if isinstance(m, ModelRequest)
                for p in m.parts
                if isinstance(p, ToolReturnPart)
            ]
            if not returned:
                self.assertIn("狂野时代", str(messages[0].parts))
                return ModelResponse(parts=[ToolCallPart("tmdb_search_movie", {"query": "狂野时代"})])
            if len(returned) == 1:
                return ModelResponse(parts=[ToolCallPart("tmdb_movie_details", {"movie_id": 42})])
            return ModelResponse(
                parts=[
                    ToolCallPart(
                        "identify_media",
                        {
                            "media_type": "movie",
                            "tmdb_id": 42,
                            "evidence_summary": "Original title and release history agree",
                            "video_resolution": "1080p",
                        },
                    )
                ]
            )

        async with httpx.AsyncClient(transport=httpx.MockTransport(respond)) as http:
            context = self.context(http)
            result = await identify(create_agent(FunctionModel(scripted)), context, "狂野时代.2025.1080p", 12)
        self.assertIsInstance(result, IdentifiedCandidate)
        self.assertEqual(context.candidates, {("movie", 42)})
        self.assertEqual(context.inspected_movies, {42})
        self.assertEqual(len(requests), 2)
        self.assertNotIn("year", requests[0].url.params)
        self.assertEqual(
            requests[1].url.params["append_to_response"], "release_dates,alternative_titles,credits"
        )

    async def test_final_identity_must_have_been_returned_by_a_tool(self):

        async def fabricated(_messages, info):
            return ModelResponse(
                parts=[
                    ToolCallPart(
                        "identify_media",
                        {
                            "outcome": "identified",
                            "media_type": "movie",
                            "tmdb_id": 123,
                            "evidence_summary": "Fabricated candidate",
                        },
                    )
                ]
            )

        async with httpx.AsyncClient() as http:
            with self.assertRaises(UnexpectedModelBehavior):
                await identify(create_agent(FunctionModel(fabricated)), self.context(http), "Unknown", 12)

    async def test_invalid_arguments_do_not_reach_http(self):
        from pydantic_ai import ModelRetry

        def forbidden(_request):
            self.fail("Invalid arguments must be rejected before HTTP")

        async with httpx.AsyncClient(transport=httpx.MockTransport(forbidden)) as http:
            for kind, arguments in (
                ("movie", {"query": "A", "year": 2025}),
                ("tv", {"query": "A", "year": "2025"}),
                ("multi", {"query": "A", "api_key": "injected"}),
                ("multi", {"query": "A", "page": True}),
                ("movie", {"query": "A", "region": None}),
            ):
                with self.subTest(arguments=arguments), self.assertRaises(ModelRetry):
                    await search(self.context(http), kind, arguments)

    async def test_multi_search_tracks_namespaces_and_returns_full_response(self):
        response = {
            "page": 1,
            "total_pages": 2,
            "total_results": 3,
            "custom": "preserved",
            "results": [
                {"id": 42, "media_type": "movie", "title": "Film"},
                {"id": 42, "media_type": "tv", "name": "Series"},
                {"id": 42, "media_type": "person", "name": "Person"},
            ],
        }
        async with httpx.AsyncClient(
            transport=httpx.MockTransport(lambda _: httpx.Response(200, json=response))
        ) as http:
            context = self.context(http)
            returned = await search(context, "multi", {"query": "A", "page": 2, "include_adult": False})
        self.assertEqual(returned, response)
        self.assertEqual(context.candidates, {("movie", 42), ("tv", 42)})

    async def test_provider_failure_is_not_empty_search(self):
        async with httpx.AsyncClient(transport=httpx.MockTransport(lambda _: httpx.Response(503))) as http:
            with self.assertRaises(ProviderError):
                await search(self.context(http), "movie", {"query": "A"})

    async def test_unresolved_is_typed_and_does_not_require_a_search(self):

        async def unresolved(_messages, info):
            return ModelResponse(
                parts=[
                    ToolCallPart(
                        "report_unresolved", {"outcome": "unresolved", "reason": "Multiple works in a bundle"}
                    )
                ]
            )

        async with httpx.AsyncClient() as http:
            result = await identify(
                create_agent(FunctionModel(unresolved)), self.context(http), "Various films", 12
            )
        self.assertIsInstance(result, Unresolved)

    async def test_authoritative_details_map_minimal_display_data(self):

        def respond(request):
            self.assertEqual(request.url.path, "/3/movie/42")
            return httpx.Response(
                200,
                json={
                    "id": 42,
                    "title": "Fixture movie",
                    "imdb_id": "tt0000042",
                    "release_date": "2024-06-12",
                    "backdrop_path": "/image.jpg",
                    "videos": {
                        "results": [
                            {"key": "unofficial", "site": "YouTube", "type": "Trailer", "official": False},
                            {"key": "fixtureclip", "site": "YouTube", "type": "Trailer", "official": True},
                        ]
                    },
                },
            )

        async with httpx.AsyncClient(transport=httpx.MockTransport(respond)) as http:
            media = await fetch_media_details(http, 42)
        self.assertEqual((media.title, media.year, media.imdb_id), ("Fixture movie", 2024, "tt0000042"))
        self.assertEqual(media.artwork_url, "https://image.tmdb.org/t/p/w1280/image.jpg")
        self.assertEqual(media.youtube_trailer_key, "fixtureclip")

    async def test_model_logs_full_tool_contracts_without_hidden_thinking(self):
        async def scripted(messages, info):
            return ModelResponse(
                parts=[
                    ThinkingPart(content="hidden-test-marker"),
                    ToolCallPart("report_unresolved", {"reason": "Cannot identify one work"}),
                ]
            )

        async with httpx.AsyncClient() as http:
            with patch("real_debrid_vault.identification.observability.log") as captured:
                await identify(create_agent(FunctionModel(scripted)), self.context(http), "Unknown", 12)
            payloads = [call.kwargs for call in captured.info.call_args_list]
            self.assertNotIn("hidden-test-marker", json.dumps(payloads))
            request = next(payload["request"] for payload in payloads if "request" in payload)
            self.assertEqual(len(request["parameters"]["function_tools"]), 5)
            self.assertEqual(
                {t["name"] for t in request["parameters"]["output_tools"]},
                {"identify_media", "report_unresolved"},
            )

    async def test_year_filter_and_unsearched_details_rejected_before_io(self):
        def forbidden(_):
            self.fail("Unvalidated operation reached upstream")

        from pydantic_ai import ModelRetry

        async with httpx.AsyncClient(transport=httpx.MockTransport(forbidden)) as http:
            context = self.context(http)
            with self.assertRaises(ModelRetry):
                await search(context, "movie", {"query": "A", "year": "2025"})
            with self.assertRaises(ModelRetry):
                await movie_details(context, {"movie_id": 20})

    async def test_empty_year_is_broad_and_detail_identity_must_match(self):
        def respond(request):
            if "/search/" in request.url.path:
                return httpx.Response(200, json={"results": [{"id": 20}]})
            return httpx.Response(200, json={"id": 21, "title": "Wrong identity", "runtime": 90})

        async with httpx.AsyncClient(transport=httpx.MockTransport(respond)) as http:
            context = self.context(http)
            await search(context, "movie", {"query": "A", "year": "", "primary_release_year": ""})
            self.assertTrue(context.searched_without_year)
            with self.assertRaises(AppError):
                await movie_details(context, {"movie_id": 20})
            self.assertEqual(context.inspected_movies, set())

    async def test_source_details_fixed_identity_and_no_private_links(self):
        from unittest.mock import AsyncMock

        async with httpx.AsyncClient() as http:
            context = self.context(http)
            auth = SimpleNamespace(
                torrent_info=AsyncMock(
                    return_value=TorrentInfo(
                        original_filename="Original title", files=[], links=["private-url"]
                    )
                )
            )
            context.authorization = auth
            result = await source_details(SimpleNamespace(deps=context))
            self.assertEqual(result["original_filename"], "Original title")
            self.assertNotIn("links", result)
            connection, source = auth.torrent_info.call_args.args
            self.assertEqual(
                (connection.connection_id, source), (context.entry.connection_id, context.entry.source_id)
            )
