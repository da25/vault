from functools import lru_cache
from pathlib import Path
from typing import Literal

from pydantic import AnyHttpUrl, Field, SecretStr, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict
from sqlalchemy.engine import make_url
from sqlalchemy.exc import ArgumentError

ROOT = Path(__file__).resolve().parents[2]


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=ROOT / ".env", extra="ignore", validate_by_name=True)

    server_port: int = Field(default=8766, ge=1, le=65535)
    frontend_port: int = Field(default=3000, ge=1, le=65535)
    public_base_url: AnyHttpUrl | None = None
    browser_origins: tuple[str, ...] = Field(
        default_factory=lambda values: tuple(
            f"http://{host}:{values['frontend_port']}" for host in ("localhost", "127.0.0.1")
        )
    )
    postgres_port: int = Field(default=55432, ge=1, le=65535, validation_alias="VAULT_POSTGRES_PORT")
    database_url: SecretStr = Field(
        default_factory=lambda values: SecretStr(
            f"postgresql+psycopg://vault:vault-local@127.0.0.1:{values['postgres_port']}/vault"
        )
    )
    # Shared open-source application ID published at https://api.real-debrid.com/#section/Authentication
    rd_public_client_id: str = "X245A4XAIBGVM"
    rd_api_token: SecretStr = SecretStr("")
    tmdb_api_key: SecretStr = SecretStr("")
    fanart_api_key: SecretStr = SecretStr("")
    ollama_url: AnyHttpUrl = AnyHttpUrl("http://127.0.0.1:11434")
    ollama_model: str | None = None
    ollama_api_key: SecretStr = SecretStr("")
    iina_enabled: bool = True
    vault_build_revision: str = Field(default="dev", pattern=r"^(dev|[0-9a-f]{7,64})$")
    sql_logging: bool = False
    log_format: Literal["console", "json"] = "console"

    @field_validator("database_url")
    @classmethod
    def postgres_url(cls, value: SecretStr) -> SecretStr:
        try:
            url = make_url(value.get_secret_value())
        except ArgumentError:
            raise ValueError("DATABASE_URL must be a PostgreSQL URL") from None
        if url.drivername != "postgresql+psycopg" or not url.database:
            raise ValueError("Use a postgresql+psycopg URL with a database name")
        return value

    @field_validator("public_base_url")
    @classmethod
    def local_playback_url(cls, url: AnyHttpUrl | None) -> AnyHttpUrl | None:
        if url is None:
            return None
        if (
            url.host not in {"localhost", "127.0.0.1"}
            or url.path not in {"", "/"}
            or url.query
            or url.fragment
            or url.username
            or url.password
        ):
            raise ValueError("Playback URL must be a loopback origin")
        return url

    @property
    def playback_origin(self) -> str:
        return (
            str(self.public_base_url).rstrip("/")
            if self.public_base_url
            else f"http://127.0.0.1:{self.server_port}"
        )


@lru_cache
def get_settings() -> Settings:
    return Settings()
