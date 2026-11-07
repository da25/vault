"""Secret-free typed Workflow and Activity inputs; execution history owns progress."""

from enum import StrEnum
from typing import Self
from uuid import UUID

from pydantic import Field, model_validator

from real_debrid_vault.synchronization.contracts import ConnectionSpec, SyncScope, Value


class ExecutionConfig(Value):
    page_size: int = Field(default=100, ge=1, le=100)
    batch_size: int = Field(default=100, ge=1, le=1000)
    connection_concurrency: int = Field(default=4, ge=1)
    identification_concurrency: int = Field(default=8, ge=1)
    scan_attempt_seconds: int = Field(default=1800, ge=1)
    scan_heartbeat_seconds: int = Field(default=60, ge=1)
    scan_total_seconds: int = Field(default=7200, ge=1)
    scan_max_attempts: int = Field(default=5, ge=1)
    identification_attempt_seconds: int = Field(default=600, ge=1)
    identification_total_seconds: int = Field(default=1800, ge=1)
    identification_max_attempts: int = Field(default=3, ge=1)
    tool_call_limit: int = Field(default=12, ge=1)
    model: str = Field(min_length=1)
    prompt_version: str = "entry-identification-v2"

    @model_validator(mode="after")
    def retry_budgets(self) -> Self:
        if self.scan_total_seconds < self.scan_attempt_seconds:
            raise ValueError("Scan retry budget must cover one attempt")
        if self.identification_total_seconds < self.identification_attempt_seconds:
            raise ValueError("Identification retry budget must cover one attempt")
        return self


class Outcome(StrEnum):
    COMPLETED = "completed"
    COMPLETED_WITH_ERRORS = "completed_with_errors"


class ScanCommand(Value):
    connection: ConnectionSpec
    sync_epoch: int = Field(gt=0)
    config: ExecutionConfig


class EntryBatchRequest(Value):
    connection_ids: tuple[UUID, ...] = Field(min_length=1)
    after: UUID | None = None
    limit: int = Field(ge=1, le=1000)


class IdentifyEntryCommand(SyncScope):
    entry_id: UUID
    config: ExecutionConfig


class SyncContinuation(Value):
    sync_epoch: int = Field(gt=0)
    cursor: UUID
    has_identification_errors: bool = False


class SyncCommand(Value):
    connections: tuple[ConnectionSpec, ...] = Field(min_length=1)
    config: ExecutionConfig
    continuation: SyncContinuation | None = None
