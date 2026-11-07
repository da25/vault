import unittest
from datetime import UTC, datetime
from unittest.mock import patch

import httpx
from pydantic import BaseModel
from real_debrid_vault.errors import ProviderError
from real_debrid_vault.providers.http import decode
from real_debrid_vault.providers.real_debrid import Torrent, torrent_page


class ProviderDecodingTests(unittest.TestCase):
    def test_torrent_array_creates_models_directly_from_json_bytes(self):
        response = httpx.Response(
            200,
            json=[
                {
                    "id": "EXAMPLE",
                    "filename": "Example.2025.mkv",
                    "bytes": 123,
                    "added": "2026-11-06T10:00:00Z",
                    "status": "downloaded",
                    "hash": "provider-hash",
                }
            ],
        )
        with patch.object(response, "json", side_effect=AssertionError("Unexpected separate JSON parse")):
            torrents = decode(response, "Real-Debrid", torrent_page)
        self.assertIsInstance(torrents[0], Torrent)
        self.assertEqual(torrents[0].added, datetime(2026, 11, 6, 10, tzinfo=UTC))
        self.assertEqual(torrents[0].bytes, 123)
        self.assertFalse(hasattr(torrents[0], "original_filename"))
        self.assertEqual(torrents[0].hash, "provider-hash")

    def test_single_model_and_invalid_responses(self):
        class Result(BaseModel):
            value: int

        with self.subTest("single object"):
            result = decode(httpx.Response(200, content=b'{"value":42}'), "TMDB", Result)
            self.assertEqual(result.value, 42)
        for body in (b"{invalid", b'{"other":42}', b'{"value":"not-an-integer"}'):
            with self.subTest(body=body), self.assertRaises(ProviderError) as caught:
                decode(httpx.Response(200, content=body), "TMDB", Result)
            self.assertIsNone(caught.exception.upstream_status)
            self.assertTrue(caught.exception.retryable)
        with self.subTest("provider rejection"), self.assertRaises(ProviderError) as caught:
            decode(httpx.Response(429, content=b"not-json"), "TMDB", Result)
        self.assertEqual(caught.exception.upstream_status, 429)
        self.assertTrue(caught.exception.retryable)
