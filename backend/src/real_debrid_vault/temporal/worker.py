"""Separate Temporal Worker process; no start dispatcher or API-process domain executor."""

import argparse
import asyncio
import os
import signal
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import httpx
import structlog
from temporalio import workflow
from temporalio.worker import Worker

from real_debrid_vault.config import get_settings
from real_debrid_vault.database import engine
from real_debrid_vault.identification.agent import create_agent, ollama_model
from real_debrid_vault.logging_config import configure_logging
from real_debrid_vault.providers.http import ProviderTransport, ScanTransport
from real_debrid_vault.synchronization.authorization import Authorization, SyncAuthorization
from real_debrid_vault.synchronization.repository import SyncRepository
from real_debrid_vault.temporal.activities import SyncActivities
from real_debrid_vault.temporal.client import TemporalSettings, connect, execution_config
from real_debrid_vault.temporal.observability import LoggingInterceptor
from real_debrid_vault.temporal.recovery import recover_terminal
from real_debrid_vault.temporal.workflows import ConnectionSyncWorkflow, SyncWorkflow

log = structlog.get_logger(__name__)


async def run(config_file: Path | None, recover: str | None) -> None:
    configure_logging()
    workflow.logger.workflow_info_on_message = False
    workflow.logger.full_workflow_info_on_extra = True
    # Only formatter execution leaves the sandbox; Workflow code stays restricted.
    workflow.logger.unsafe_disable_sandbox()
    settings = get_settings()
    temporal_settings = TemporalSettings()
    repository = SyncRepository(engine)
    client = await connect(temporal_settings)
    if recover is not None:
        try:
            await recover_terminal(client, repository, recover)
        finally:
            engine.dispose()
        return
    policy = execution_config(config_file or temporal_settings.execution_config)
    model = ollama_model(policy.model, str(settings.ollama_url), settings.ollama_api_key.get_secret_value())
    slots = max(8, policy.connection_concurrency + 4) + policy.identification_concurrency
    try:
        with (
            ThreadPoolExecutor(max_workers=slots) as executor,
            httpx.Client(
                timeout=15,
                transport=ScanTransport(),
                trust_env=False,
            ) as scan_http,
        ):
            async with httpx.AsyncClient(timeout=60, transport=ProviderTransport(), trust_env=False) as http:
                operations = SyncActivities(
                    repository,
                    SyncAuthorization(engine, scan_http),
                    scan_http,
                    http,
                    create_agent(model),
                    policy,
                    source_authorization=Authorization(engine, http),
                )
                async with Worker(
                    client,
                    identity=f"vault-worker/{os.getpid()}",
                    task_queue=temporal_settings.task_queue,
                    workflows=[SyncWorkflow, ConnectionSyncWorkflow],
                    activities=operations.registered(),
                    activity_executor=executor,
                    max_concurrent_activities=slots,
                    interceptors=[LoggingInterceptor()],
                ):
                    log.info("Temporal Worker started", temporal=temporal_settings, policy=policy)
                    stopped = asyncio.Event()
                    loop = asyncio.get_running_loop()
                    for signum in (signal.SIGINT, signal.SIGTERM):
                        loop.add_signal_handler(signum, stopped.set)
                    try:
                        await stopped.wait()
                    finally:
                        for signum in (signal.SIGINT, signal.SIGTERM):
                            loop.remove_signal_handler(signum)
    finally:
        await model.client.close()
        engine.dispose()


def main() -> None:
    parser = argparse.ArgumentParser(description="Vault Temporal Worker and verified terminal recovery")
    parser.add_argument(
        "--execution-config",
        type=Path,
        help="Secret-free policy JSON; configure the API with TEMPORAL_EXECUTION_CONFIG too",
    )
    parser.add_argument(
        "--recover-terminal",
        metavar="RUN_ID",
        help="Revoke writes for this verified terminal native Temporal execution chain",
    )
    args = parser.parse_args()
    asyncio.run(run(args.execution_config, args.recover_terminal))


if __name__ == "__main__":
    main()
