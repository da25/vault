"""
scanner/rd_api.py — Real-Debrid REST API scanner.

One row per TORRENT FOLDER. No per-file recursion during sync.
GET /torrents (paginated list only) → N RDTorrent records.
Per-torrent file info is fetched only at play time in api/stream.py.
"""
import asyncio

import httpx

from real_debrid_vault.logging_config import get_logger

logger = get_logger(__name__)

RD_API = "https://api.real-debrid.com/rest/1.0"


class RDTorrent:
    """One torrent folder = one version of a film in Real-Debrid."""
    __slots__ = ("folder_name", "rd_torrent_id", "file_size", "rd_modified_at")

    def __init__(self, *, folder_name: str, rd_torrent_id: str,
                 file_size: int, rd_modified_at: str):
        self.folder_name    = folder_name
        self.rd_torrent_id  = rd_torrent_id
        self.file_size      = file_size
        self.rd_modified_at = rd_modified_at

    def to_dict(self) -> dict:
        return {s: getattr(self, s) for s in self.__slots__}


async def _get_all_torrents(client: httpx.AsyncClient, token: str) -> list[dict]:
    """Paginate through GET /torrents until all pages fetched."""
    all_torrents: list[dict] = []
    page = 1
    while True:
        r = await client.get(
            f"{RD_API}/torrents",
            headers={"Authorization": f"Bearer {token}"},
            params={"page": page, "limit": 100},
            timeout=15,
        )
        if r.status_code == 204:
            break
        r.raise_for_status()
        batch = r.json()
        if not batch:
            break
        all_torrents.extend(batch)
        logger.debug("rd_api.torrents_page", page=page, count=len(batch))
        if len(batch) < 100:
            break
        page += 1
    logger.info("rd_api.torrents_fetched", total=len(all_torrents))
    return all_torrents


async def scan_library(token: str) -> list[RDTorrent]:
    """
    Scan Real-Debrid library — returns one RDTorrent per torrent folder.
    No per-torrent info calls. Single paginated request.
    """
    async with httpx.AsyncClient() as client:
        torrents = await _get_all_torrents(client, token)

    ready = [t for t in torrents if t.get("status") == "downloaded"]
    logger.info("rd_api.ready_torrents", total=len(torrents), ready=len(ready))

    result = []
    for t in ready:
        folder_name = t.get("original_filename") or t.get("filename") or t["id"]
        result.append(RDTorrent(
            folder_name    = folder_name,
            rd_torrent_id  = t["id"],
            file_size      = t.get("bytes", 0),
            rd_modified_at = (t.get("added", "")[:19] or "").replace("T", " "),
        ))

    logger.info("rd_api.scan_complete", torrents=len(result))
    return result
