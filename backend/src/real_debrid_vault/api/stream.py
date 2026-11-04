"""
api/stream.py — On-demand streaming via Real-Debrid unrestrict.

GET /api/stream/{entry_id}
  1. Load RealDebridEntry → get rd_torrent_id
  2. Call GET /torrents/info/{rd_torrent_id} → find max file among selected
  3. Call POST /unrestrict/link with the active access token
  4. Return HTTP 307 redirect to the direct CDN URL

IINA (and any HTTP client) follows the redirect and streams directly from
Real-Debrid's CDN. No local streaming server needed.

Unrestricted URLs expire (~24h). We don't cache them — unrestrict is fast
(~100ms) and play events are infrequent.
"""
from typing import Annotated

import httpx
import structlog
from fastapi import APIRouter, Depends, HTTPException
from fastapi.responses import RedirectResponse
from sqlmodel import Session

from real_debrid_vault.api.auth import get_active_token
from real_debrid_vault.database import get_session
from real_debrid_vault.models import RealDebridEntry

router = APIRouter(prefix="/api/stream", tags=["stream"])
logger = structlog.get_logger(__name__)

RD_API = "https://api.real-debrid.com/rest/1.0"

DbSession = Annotated[Session, Depends(get_session)]


@router.get("/{entry_id}", summary="Unrestrict and stream a movie via Real-Debrid CDN")
async def stream_entry(entry_id: int, session: DbSession) -> RedirectResponse:
    """
    Fetch torrent info at play time, find the largest selected file,
    unrestrict via RD API, and redirect to the direct CDN URL.

    The redirect (307) is followed by IINA/VLC/any HTTP client automatically.
    Links are fetched fresh every call — RD links expire.

    Requires an active Real-Debrid connection (POST /api/auth/rd/connect).
    """
    entry = session.get(RealDebridEntry, entry_id)
    if not entry:
        raise HTTPException(404, f"Entry {entry_id} not found")
    if not entry.rd_torrent_id:
        raise HTTPException(404, "No torrent ID for this entry — re-run sync to populate")

    token = get_active_token(session)
    if not token:
        raise HTTPException(401, "Real-Debrid not connected. Use POST /api/auth/rd/connect first.")

    async with httpx.AsyncClient() as client:
        info_r = await client.get(
            f"{RD_API}/torrents/info/{entry.rd_torrent_id}",
            headers={"Authorization": f"Bearer {token}"},
            timeout=10,
        )
        if info_r.status_code == 401:
            raise HTTPException(401, "Real-Debrid token expired — use POST /api/auth/rd/refresh")
        info_r.raise_for_status()
        info = info_r.json()

        files   = info.get("files", [])
        links   = info.get("links", [])
        selected = [f for f in files if f.get("selected") == 1]

        if not selected or not links:
            raise HTTPException(404, "No playable files in this torrent")

        paired = list(zip(selected, links))
        best_file, best_link = max(paired, key=lambda x: x[0].get("bytes", 0))

        unrestrict_r = await client.post(
            f"{RD_API}/unrestrict/link",
            headers={"Authorization": f"Bearer {token}"},
            data={"link": best_link},
            timeout=10,
        )
        if unrestrict_r.status_code == 401:
            raise HTTPException(401, "Real-Debrid token expired — use POST /api/auth/rd/refresh")
        unrestrict_r.raise_for_status()
        result = unrestrict_r.json()

    direct_url = result.get("download")
    if not direct_url:
        raise HTTPException(502, f"RD unrestrict returned no download URL: {result}")

    logger.info(
        "stream.unrestricted",
        entry_id   = entry_id,
        folder     = entry.folder_name,
        file_bytes = best_file.get("bytes"),
        streamable = result.get("streamable"),
        host       = result.get("host"),
    )

    return RedirectResponse(url=direct_url, status_code=307)
