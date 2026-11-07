"""Temporal adapters: sync database/scanning work and native async identification."""

from collections.abc import Generator
from contextlib import contextmanager

import httpx
import structlog
from pydantic import ValidationError
from pydantic_ai import Agent
from pydantic_ai.exceptions import ModelConnectionError, ModelHTTPError, UnexpectedModelBehavior
from sqlalchemy.exc import IntegrityError, SQLAlchemyError
from temporalio import activity
from temporalio.exceptions import ApplicationError, CancelledError, is_cancelled_exception

from real_debrid_vault.errors import AppError, database_unavailable
from real_debrid_vault.identification.agent import PROMPT_VERSION, Identification
from real_debrid_vault.identification.service import identify_entry
from real_debrid_vault.identification.tools import IdentificationContext
from real_debrid_vault.providers.http import request_once_sync
from real_debrid_vault.providers.real_debrid import REST, bearer, scan_pages
from real_debrid_vault.synchronization.authorization import Authorization, SyncAuthorization
from real_debrid_vault.synchronization.contracts import EntryBatch, SyncScope
from real_debrid_vault.synchronization.repository import SyncRepository
from real_debrid_vault.temporal.contracts import (
    EntryBatchRequest,
    ExecutionConfig,
    IdentifyEntryCommand,
    ScanCommand,
)

log = structlog.get_logger(__name__)


@contextmanager
def activity_errors(command: object) -> Generator[None]:
    """Retain full local diagnostics without putting private provider errors into history."""
    with structlog.contextvars.bound_contextvars(execution=activity.info(), command=command):
        try:
            yield
        except ApplicationError:
            raise
        except Exception as exc:
            if is_cancelled_exception(exc):
                raise
            log.error("Sync Activity failed", error=exc)
            if isinstance(exc, AppError):
                code, retryable = exc.code, exc.retryable
            elif isinstance(exc, ModelHTTPError):
                code, retryable = (
                    "model_request_failed",
                    exc.status_code in {408, 429} or exc.status_code >= 500,
                )
            elif isinstance(exc, (ModelConnectionError, httpx.RequestError, TimeoutError)):
                code, retryable = "model_connection_failed", True
            elif isinstance(exc, (ValidationError, UnexpectedModelBehavior, IntegrityError, ValueError)):
                code, retryable = "invalid_operation_data", False
            elif isinstance(exc, SQLAlchemyError):
                retryable = database_unavailable(exc)
                code = "database_unavailable" if retryable else "database_error"
            else:
                code, retryable = "operation_failed", False
            raise ApplicationError(code, type=code, non_retryable=not retryable) from None


def checkpoint() -> None:
    activity.heartbeat()
    if activity.is_cancelled():
        raise CancelledError("Scan cancellation requested")


class SyncActivities:
    def __init__(
        self,
        repository: SyncRepository,
        authorization: SyncAuthorization,
        scan_http: httpx.Client,
        http: httpx.AsyncClient,
        agent: Agent[IdentificationContext, Identification],
        config: ExecutionConfig,
        *,
        source_authorization: Authorization,
    ):
        self.repository = repository
        self.authorization = authorization
        self.scan_http = scan_http
        self.http = http
        self.agent = agent
        self.config = config
        self.source_authorization = source_authorization

    @activity.defn(name="allocate_sync_epoch", no_thread_cancel_exception=True)
    def allocate(self) -> int:
        with activity_errors({"operation": "allocate_sync_epoch"}):
            return self.repository.allocate_sync_epoch()

    @activity.defn(name="initialize_sync", no_thread_cancel_exception=True)
    def initialize(self, command: SyncScope) -> None:
        with activity_errors(command):
            self.repository.initialize_sync(command)

    @activity.defn(name="scan_connection", no_thread_cancel_exception=True)
    def scan(self, command: ScanCommand) -> None:
        with activity_errors(command):
            checkpoint()
            attempt = self.repository.start_scan(
                command.connection, command.sync_epoch, activity.info().attempt
            )
            spec = command.connection

            def fetch(page: int, limit: int) -> httpx.Response:
                checkpoint()
                token = self.authorization.token(spec.connection_id, spec.generation)
                checkpoint()
                response = request_once_sync(
                    self.scan_http,
                    "Real-Debrid",
                    "GET",
                    f"{REST}/torrents",
                    headers=bearer(token),
                    params={"page": page, "limit": limit},
                )
                if response.status_code == 401:
                    checkpoint()
                    token = self.authorization.token(spec.connection_id, spec.generation, rejected=token)
                    checkpoint()
                    response = request_once_sync(
                        self.scan_http,
                        "Real-Debrid",
                        "GET",
                        f"{REST}/torrents",
                        headers=bearer(token),
                        params={"page": page, "limit": limit},
                    )
                checkpoint()
                return response

            for page in scan_pages(fetch, limit=command.config.page_size):
                self.repository.save_page(attempt, tuple(torrent.to_source_entry() for torrent in page))
                checkpoint()
            self.repository.finish_scan(attempt)
            checkpoint()

    @activity.defn(name="select_entry_batch", no_thread_cancel_exception=True)
    def select(self, command: EntryBatchRequest) -> EntryBatch:
        with activity_errors(command):
            return self.repository.select_batch(command.connection_ids, command.after, command.limit)

    @activity.defn(name="identify_entry")
    async def identify(self, command: IdentifyEntryCommand) -> None:
        if command.config.model != self.config.model or command.config.prompt_version != PROMPT_VERSION:
            raise ApplicationError(
                "Worker does not support this frozen identification policy",
                type="unsupported_execution_policy",
                non_retryable=True,
            )
        with activity_errors(command):
            await identify_entry(
                command, self.repository, self.http, self.agent, authorization=self.source_authorization
            )

    @activity.defn(name="close_sync", no_thread_cancel_exception=True)
    def close(self, epoch: int) -> None:
        with activity_errors({"sync_epoch": epoch}):
            self.repository.close_sync(epoch)

    def registered(self):
        return [self.allocate, self.initialize, self.scan, self.select, self.identify, self.close]
