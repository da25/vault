from datetime import timedelta
from pathlib import Path

import structlog
from pydantic import Field, ValidationError
from pydantic_settings import BaseSettings, SettingsConfigDict
from temporalio.client import Client
from temporalio.contrib.pydantic import pydantic_data_converter

from real_debrid_vault.config import ROOT, get_settings
from real_debrid_vault.errors import AppError
from real_debrid_vault.temporal.contracts import ExecutionConfig

WORKFLOW_ID = "vault-sync"
TEMPORAL_TIMEOUT = timedelta(seconds=5)
log = structlog.get_logger(__name__)


class TemporalSettings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="TEMPORAL_", env_file=ROOT / ".env", extra="ignore")
    address: str = "127.0.0.1:7233"
    ui_port: int = Field(default=8233, ge=1, le=65535)
    namespace: str = "vault"
    task_queue: str = "vault-sync"
    execution_config: Path | None = None


def execution_config(path: Path | None = None) -> ExecutionConfig:
    if path is not None:
        try:
            return ExecutionConfig.model_validate_json(path.read_text())
        except (OSError, ValidationError) as exc:
            log.error("Sync execution configuration invalid", path=path, error=exc)
            raise AppError(
                "execution_config_invalid", "Check TEMPORAL_EXECUTION_CONFIG before syncing"
            ) from exc
    model = get_settings().ollama_model
    if not model:
        raise AppError("model_unconfigured", "Set OLLAMA_MODEL before syncing")
    return ExecutionConfig(model=model)


async def connect(settings: TemporalSettings, *, lazy: bool = False) -> Client:
    return await Client.connect(
        settings.address,
        namespace=settings.namespace,
        data_converter=pydantic_data_converter,
        lazy=lazy,
        connect_timeout=TEMPORAL_TIMEOUT,
    )
