import unittest

import httpx
from real_debrid_vault.errors import AppError
from real_debrid_vault.providers.real_debrid import scan_pages


def item(id, status="downloaded"):
    return {"id": id, "filename": id, "bytes": 1, "status": status}


class ProviderPageTests(unittest.TestCase):
    def test_downloaded_invariant_validates_whole_page_before_yield(self):
        def fetch(page, limit):
            return httpx.Response(200, json=[item("A"), item("B", "downloading")])

        yielded = []
        with self.assertRaises(AppError) as caught:
            for page in scan_pages(fetch, limit=2):
                yielded.append(tuple(torrent.to_source_entry() for torrent in page))
        self.assertEqual(caught.exception.code, "torrent_not_downloaded")
        self.assertEqual(yielded, [])

    def test_incomplete_headers_pages_and_invalid_responses_fail(self):
        for failure in ("total", "short", "malformed", "status", "header", "oversize"):

            def fetch(page, limit, failure=failure):
                if page == 1:
                    return httpx.Response(200, headers={"X-Total-Count": "3"}, json=[item("A"), item("B")])
                if failure == "malformed":
                    return httpx.Response(200, content=b"{invalid")
                if failure == "status":
                    return httpx.Response(403)
                total = "4" if failure == "total" else "invalid" if failure == "header" else "3"
                values = (
                    []
                    if failure == "short"
                    else [item("C"), item("D"), item("E")]
                    if failure == "oversize"
                    else [item("C")]
                )
                return httpx.Response(200, headers={"X-Total-Count": total}, json=values)

            with self.subTest(failure=failure), self.assertRaises(AppError):
                for _ in scan_pages(fetch, limit=2):
                    pass

    def test_empty_account_and_exact_multiple_without_total(self):
        for empty in (httpx.Response(204), httpx.Response(200, headers={"X-Total-Count": "0"}, json=[])):

            def fetch(page, limit, empty=empty):
                return empty

            self.assertEqual([batch for batch in scan_pages(fetch)], [[]])
        pages = []

        def fetch(page, limit):
            pages.append(page)
            return httpx.Response(200, json=[item("A"), item("B")] if page == 1 else [])

        self.assertEqual([len(batch) for batch in scan_pages(fetch, limit=2)], [2, 0])
        self.assertEqual(pages, [1, 2])
