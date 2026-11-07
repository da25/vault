import asyncio

from support import DatabaseTestCase  # isort: split

import httpx
from provider_fixtures import provider
from real_debrid_vault.database import engine
from real_debrid_vault.errors import AppError
from real_debrid_vault.playback import Playable, Tickets, is_video, resolve, video_size
from real_debrid_vault.providers.real_debrid import TorrentFile
from real_debrid_vault.synchronization.authorization import Authorization


class PlaybackTests(DatabaseTestCase):
    def test_signed_tickets_bind_connection_generation_and_purpose(self):
        account = self.account()
        tickets = Tickets()
        ticket = tickets.issue(account, "stream", "grant")
        self.assertEqual(tickets.validate("stream", ticket), (account, "grant"))
        with self.assertRaises(AppError):
            tickets.validate("playlist", ticket)
        with self.assertRaises(AppError):
            tickets.validate("stream", ticket + "tampered")
        other = self.account()
        self.assertNotEqual(account, other)

    def test_source_sizes_and_explicit_ambiguity(self):
        account, entry_id, _ = self.seed_entry()
        paths = []

        async def respond(request):
            paths.append(request.url.path)
            await asyncio.sleep(0)
            return provider(request)

        async def exercise():
            entry = Playable(entry_id, "Fixture", "A", account)
            async with httpx.AsyncClient(transport=httpx.MockTransport(respond)) as http:
                service = Authorization(engine, http)
                self.assertEqual(
                    await asyncio.gather(video_size(service, entry), video_size(service, entry)),
                    [9_000_000_000, 9_000_000_000],
                )
                self.assertEqual(
                    await resolve(service, entry, None),
                    "https://cdn.example.test/film.mkv",
                )

            def multiple(_):
                return httpx.Response(
                    200,
                    json={
                        "files": [
                            {"id": 1, "path": "/Sample.mkv", "bytes": 1, "selected": 1},
                            {"id": 2, "path": "/Feature.mkv", "bytes": 9, "selected": 1},
                        ],
                        "links": ["first", "second"],
                    },
                )

            async with httpx.AsyncClient(transport=httpx.MockTransport(multiple)) as http:
                service = Authorization(engine, http)
                choices = await resolve(service, entry, None)
                self.assertEqual([choice.id for choice in choices], [1, 2])
                self.assertIsNone(await video_size(service, entry))

        asyncio.run(exercise())
        self.assertEqual(paths.count("/rest/1.0/torrents/info/A"), 3)

    def test_file_format_check_does_not_infer_a_feature_from_its_name(self):
        for path in ("/sample.mkv", "/extras/feature.MP4", "/Anything.mp4"):
            self.assertTrue(is_video(TorrentFile(id=1, path=path, bytes=1, selected=1)))
        self.assertFalse(is_video(TorrentFile(id=1, path="/Film.txt", bytes=1, selected=1)))
