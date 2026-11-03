from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict
from functools import lru_cache

ROOT = Path(__file__).parent.parent.parent  # backend/


class Settings(BaseSettings):
    tmdb_api_key: str = ""
    rclone_remote: str = "realdebrid:"
    stream_base_url: str = "http://localhost:8765"
    tmdb_poster_base: str = "https://image.tmdb.org/t/p/w500"
    database_url: str = f"sqlite:///{ROOT / 'real_debrid_vault.db'}"
    iina_cli: Path = Path("/Applications/IINA.app/Contents/MacOS/iina-cli")
    server_port: int = 8766

    model_config = SettingsConfigDict(
        env_file=ROOT / ".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )


@lru_cache
def get_settings() -> Settings:
    return Settings()
