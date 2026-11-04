import subprocess
from pathlib import Path

import structlog
from fastapi import APIRouter, HTTPException
from fastapi.responses import FileResponse
from pydantic import BaseModel

from real_debrid_vault.config import get_settings

router   = APIRouter(prefix="/api", tags=["playlist"])
logger   = structlog.get_logger(__name__)
settings = get_settings()

ROOT          = Path(settings.database_url.replace("sqlite:///", "")).parent
PLAYLIST_PATH = ROOT / "playlist.m3u8"


class PlaylistItem(BaseModel):
    title: str
    url:   str


class PlayRequest(BaseModel):
    items: list[PlaylistItem]


def _write_m3u8(items: list[PlaylistItem]) -> str:
    lines = ["#EXTM3U"]
    for item in items:
        lines.append(f"#EXTINF:-1,{item.title}")
        lines.append(item.url)
    PLAYLIST_PATH.write_text("\n".join(lines) + "\n", encoding="utf-8")
    # Use public_base_url so the URL works from any client, not just localhost
    return f"{settings.public_base_url}/playlist.m3u8"


def _open_iina(playlist_url: str) -> None:
    if settings.iina_cli.exists():
        cmd = [str(settings.iina_cli), "--no-stdin", playlist_url]
    else:
        cmd = ["open", "-a", "IINA", playlist_url]
    subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


@router.post("/play")
def play(req: PlayRequest) -> dict:
    if not req.items:
        raise HTTPException(status_code=400, detail="No items provided")
    playlist_url = _write_m3u8(req.items)
    _open_iina(playlist_url)
    logger.info("playlist.play",
                count=len(req.items),
                playlist_url=playlist_url,
                items=[item.model_dump() for item in req.items])
    return {"ok": True, "playlist_url": playlist_url, "count": len(req.items)}


@router.get("/playlist.m3u8", include_in_schema=False)
def serve_playlist() -> FileResponse:
    if not PLAYLIST_PATH.exists():
        raise HTTPException(status_code=404, detail="No playlist yet — use POST /api/play first")
    return FileResponse(PLAYLIST_PATH, media_type="audio/x-mpegurl")
