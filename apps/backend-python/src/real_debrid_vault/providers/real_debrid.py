from collections.abc import Callable, Iterator
from itertools import count
from typing import Literal

import httpx
import structlog
from pydantic import AwareDatetime, BaseModel, Field, TypeAdapter

from real_debrid_vault.errors import AppError
from real_debrid_vault.providers.http import decode, request
from real_debrid_vault.synchronization.contracts import SourceEntry

REST = "https://api.real-debrid.com/rest/1.0"
OAUTH = "https://api.real-debrid.com/oauth/v2"
GRANT = "http://oauth.net/grant_type/device/1.0"
log = structlog.get_logger(__name__)


class Torrent(BaseModel):
    id: str = Field(pattern=r"^[A-Za-z0-9_-]{1,100}$")
    filename: str = Field(min_length=1)
    bytes: int = Field(ge=0, le=2**63 - 1)
    added: AwareDatetime | None = None
    status: str
    hash: str | None = None
    ended: AwareDatetime | None = None

    def to_source_entry(self) -> SourceEntry:
        """Map list fields verbatim; the name is not an individual-file claim."""

        if self.status != "downloaded":
            log.error("Real-Debrid torrent is not downloaded", torrent=self)
            raise AppError(
                "torrent_not_downloaded",
                f"Torrent {self.id} ({self.filename}) has status {self.status!r}; "
                "sync requires every torrent to be 'downloaded'. Retry after it finishes.",
            )
        return SourceEntry(
            source_id=self.id,
            name=self.filename,
            hash=self.hash,
            size_bytes=self.bytes,
            status=self.status,
            added_at=self.added,
            completed_at=self.ended,
        )


torrent_page = TypeAdapter(list[Torrent])


def bearer(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def scan_pages(
    fetch_page: Callable[[int, int], httpx.Response], *, limit: int = 100
) -> Iterator[list[Torrent]]:
    observed = 0
    expected_total = None
    for page in count(1):
        response = fetch_page(page, limit)
        total = response.headers.get("X-Total-Count")
        if total is not None:
            if (
                not total.isascii()
                or not total.isdecimal()
                or len(total) > 20
                or (expected_total is not None and int(total) != expected_total)
            ):
                break
            expected_total = int(total)
        batch = [] if response.status_code == 204 else decode(response, "Real-Debrid", torrent_page)
        if len(batch) > limit or len({torrent.id for torrent in batch}) != len(batch):
            break
        observed += len(batch)
        complete = expected_total == observed or (expected_total is None and len(batch) < limit)
        if (expected_total is not None and observed > expected_total) or (
            len(batch) < limit and not complete
        ):
            break
        yield batch
        if complete:
            return
    raise AppError(
        "incomplete_snapshot",
        "Real-Debrid returned an incomplete or changing library. Retry sync.",
        retryable=True,
    )


class TorrentFile(BaseModel):
    id: int = Field(gt=0)
    path: str
    bytes: int = Field(ge=0)
    selected: Literal[0, 1]


class TorrentInfo(BaseModel):
    filename: str | None = None
    original_filename: str | None = None
    files: list[TorrentFile]
    links: list[str]


class Unrestricted(BaseModel):
    download: str
    filename: str


async def torrent_info(client: httpx.AsyncClient, token: str, torrent_id: str) -> TorrentInfo:
    response = await request(
        client, "Real-Debrid", "GET", f"{REST}/torrents/info/{torrent_id}", headers=bearer(token)
    )
    return decode(response, "Real-Debrid", TorrentInfo)


async def unrestrict(client: httpx.AsyncClient, token: str, link: str) -> Unrestricted:
    response = await request(
        client, "Real-Debrid", "POST", f"{REST}/unrestrict/link", headers=bearer(token), data={"link": link}
    )
    return decode(response, "Real-Debrid", Unrestricted)
