"""
scanner/title_extractor.py — LLM-powered PARSING of torrent folder names.

IMPORTANT: This produces PARSED data, not structured/canonical data.
  - Parsed:    parsed_title="Decision to Leave" (LLM inference, uncertain)
  - Canonical: movie.tmdb_id=951491             (TMDB-confirmed, authoritative)

Uses LiteLLM for provider-agnostic calls. Switching between local Ollama,
Ollama cloud, or any other provider is a config string change — no code change.

No regex fallback — assumes LLM is always available.
"""
import asyncio
import re
from typing import Optional

import litellm
import structlog
from pydantic import BaseModel
from rich.progress import Progress

from real_debrid_vault.config import get_settings

logger   = structlog.get_logger(__name__)
settings = get_settings()

# Suppress LiteLLM's own verbose logging
litellm.suppress_debug_info = True

_SYSTEM_PROMPT = """You extract metadata from torrent folder names for a film library.
Return JSON matching the schema exactly.

Fields:
- title: clean film/show name, fix typos, no technical tags, no edition markers
- year: 4-digit string or null
- is_movie: true for films; false for TV episodes, sports events, anime series, talk shows, multi-film collections
- edition: "Criterion Collection", "Director's Cut", "SE", "Special Edition", "Theatrical Cut" — null if standard release
- quality: "4K", "1080p", "720p", "480p" — null if unknown
- codec: "x265", "HEVC", "x264", "AVC", "AV1" — null if unknown
- confidence: 0.0-1.0

Strip ALL: resolution tags (1080p/2160p/4K), codec names (x265/HEVC/AVC), release groups (RARBG/YTS/EPSiLON),
HDR/DV markers, audio tags (DTS/AAC/AC3), website names (www.*.com), leading [tag] prefixes like [ENTE].

Edition markers (SE, DC, CC, Criterion, Director's Cut, Special Edition, Theatrical) go in 'edition', NOT in title.
Fix obvious typos (e.g. "Sorceres" → "Sorcerer's").
Non-English: use the most well-known international/English title."""


class TitleExtraction(BaseModel):
    title:      str
    year:       Optional[str] = None
    is_movie:   bool          = True
    edition:    Optional[str] = None    # "Criterion Collection", "SE", "Director's Cut"
    quality:    Optional[str] = None    # "4K", "1080p", "720p"
    codec:      Optional[str] = None    # "x265", "HEVC", "x264", "AV1"
    confidence: float         = 1.0


def _get_litellm_config() -> tuple[str, dict]:
    """
    Return (model_string, extra_kwargs) for litellm.completion().

    Ollama cloud uses its own API format (not OpenAI-compatible), so we use
    the ollama/ provider prefix with the cloud base URL and API key in headers.
    """
    if settings.ollama_api_key:
        return (
            f"ollama/{settings.ollama_model}",
            {
                "api_base": "https://ollama.com",
                "api_key":  settings.ollama_api_key,
            },
        )
    return (
        f"ollama/{settings.ollama_model}",
        {"api_base": settings.ollama_url},
    )


def _litellm_extract_sync(folder_name: str) -> TitleExtraction:
    """Synchronous LiteLLM call — run via asyncio.to_thread for parallelism."""
    model, kwargs = _get_litellm_config()
    response = litellm.completion(
        model=model,
        messages=[
            {"role": "system", "content": _SYSTEM_PROMPT},
            {"role": "user",   "content": f'folder: "{folder_name}"'},
        ],
        response_format={"type": "json_object"},
        temperature=0,
        **kwargs,
    )
    content = response.choices[0].message.content or ""
    json_match = re.search(r'\{[^{}]*\}', content, re.DOTALL)
    if not json_match:
        raise ValueError(f"No JSON in LLM response: {content[:120]}")
    return TitleExtraction.model_validate_json(json_match.group())


async def parse_folder_name(
    folder_name: str,
    semaphore: asyncio.Semaphore,
) -> TitleExtraction:
    """Parse a single folder name via LiteLLM. Raises on LLM failure — no fallback."""
    async with semaphore:
        result = await asyncio.to_thread(_litellm_extract_sync, folder_name)
        if not result.title.strip():
            raise ValueError(f"LLM returned empty title for folder: {folder_name!r}")
        logger.info("title_extractor.llm_result",
                    folder=folder_name, extraction=result.model_dump())
        return result


async def parse_folder_names_parallel(
    folders: list[str],
    progress: Progress,
    task_id: int,
) -> list[TitleExtraction | Exception]:
    """Fan out all LLM parsing calls concurrently — max 3 in-flight (inference is heavy)."""
    semaphore = asyncio.Semaphore(3)

    async def _one(folder: str) -> TitleExtraction | Exception:
        try:
            result = await parse_folder_name(folder, semaphore)
            progress.update(task_id, advance=1, description=f"[dim]{result.title[:40]}[/]")
            return result
        except Exception as exc:
            progress.update(task_id, advance=1)
            logger.warning("title_extractor.parse_failed", folder=folder, error=str(exc))
            return exc

    return await asyncio.gather(*[_one(f) for f in folders])
