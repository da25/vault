"""
config.py — All application settings, loaded from environment / .env file.

Environment profiles:
  development  (default) — SQLite, local Ollama, verbose logging
  production               — PostgreSQL, cloud Ollama, JSON logs, Secret Manager

Pydantic-settings resolves values in this order (highest wins):
  1. Environment variables  (PUBLIC_BASE_URL=...)
  2. .env file              (backend/.env)
  3. Defaults below

Real-Debrid auth: connect via POST /api/auth/rd/connect (OAuth device flow).
Tokens are stored in rd_connection DB table, not .env.
For single-user dev shortcut, set rd_api_token in .env directly.
"""
from pathlib import Path
from typing import Literal

from functools import lru_cache
from pydantic_settings import BaseSettings, SettingsConfigDict

ROOT = Path(__file__).parent.parent.parent  # backend/


class Settings(BaseSettings):
    # ── Environment ───────────────────────────────────────────────────────────
    environment: Literal["development", "production"] = "development"

    # ── Server ────────────────────────────────────────────────────────────────
    server_port:     int  = 8766
    # Public-facing base URL — used in M3U8 playlist URLs and stream redirects.
    # In production: https://api.yourdomain.com
    public_base_url: str  = "http://localhost:8766"
    cors_origins:    list[str] = ["http://localhost:3000", "http://localhost:8766"]

    # ── Database ──────────────────────────────────────────────────────────────
    database_url:    str  = f"sqlite:///{ROOT / 'real_debrid_vault.db'}"

    # ── Logging ───────────────────────────────────────────────────────────────
    log_dir:         Path = Path.home() / ".logs"

    # ── Real-Debrid ───────────────────────────────────────────────────────────
    rd_public_client_id: str = "X245A4XAIBGVM"  # RD open-source public client ID
    rd_api_token:        str = ""               # personal token (dev shortcut; prefer device flow)
    # OAuth device flow tokens — set automatically after POST /api/auth/rd/connect
    rd_access_token:     str = ""
    rd_refresh_token:    str = ""
    rd_client_id:        str = ""               # per-device, from device flow exchange
    rd_client_secret:    str = ""               # per-device, from device flow exchange

    # ── TMDB ──────────────────────────────────────────────────────────────────
    tmdb_api_key:        str = ""
    tmdb_poster_base:    str = "https://image.tmdb.org/t/p/w500"
    tmdb_backdrop_base:  str = "https://image.tmdb.org/t/p/w1280"

    # ── Fanart.tv ─────────────────────────────────────────────────────────────
    fanart_api_key:      str = ""  # https://fanart.tv — for moviethumb (horizontal movie posters)

    # ── Playback ──────────────────────────────────────────────────────────────
    iina_cli: Path = Path("/Applications/IINA.app/Contents/MacOS/iina-cli")

    # ── Ollama ────────────────────────────────────────────────────────────────
    ollama_url:      str = "http://localhost:11434"  # ignored when ollama_api_key is set
    ollama_model:    str = "gemma4:31b"              # cloud model; "qwen2.5:3b" for local-only
    ollama_api_key:  str = ""                        # set → routes to ollama.com cloud

    model_config = SettingsConfigDict(
        env_file=ROOT / ".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    @property
    def is_production(self) -> bool:
        return self.environment == "production"

    @property
    def rd_configured(self) -> bool:
        """True if any Real-Debrid API credentials exist."""
        return bool(self.rd_api_token or self.rd_access_token)


@lru_cache
def get_settings() -> Settings:
    return Settings()
