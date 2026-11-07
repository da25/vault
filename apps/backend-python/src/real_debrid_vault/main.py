from contextlib import asynccontextmanager
from functools import partial

import httpx
from fastapi import FastAPI

from real_debrid_vault.api import auth, connections, health, media, playback, sync
from real_debrid_vault.api.deps import Services
from real_debrid_vault.api.errors import install_error_handlers
from real_debrid_vault.api.middleware import LocalAccessMiddleware, RequestContextMiddleware
from real_debrid_vault.connections import DeviceAuthorization
from real_debrid_vault.database import engine
from real_debrid_vault.logging_config import configure_logging
from real_debrid_vault.playback import Tickets
from real_debrid_vault.providers.http import ProviderTransport
from real_debrid_vault.synchronization.authorization import Authorization
from real_debrid_vault.synchronization.repository import SyncRepository
from real_debrid_vault.temporal.client import TemporalSettings, connect


@asynccontextmanager
async def lifespan(app: FastAPI, transport: httpx.AsyncBaseTransport | None = None):
    configure_logging()
    execution = TemporalSettings()
    temporal = await connect(execution, lazy=True)
    async with httpx.AsyncClient(
        timeout=60, transport=transport if transport is not None else ProviderTransport(), trust_env=False
    ) as http:
        devices = DeviceAuthorization(http)
        repository = SyncRepository(engine)
        app.state.services = Services(
            http, devices, Authorization(engine, http), Tickets(), temporal, repository, execution
        )
        await devices.import_configured_token()
        yield


def create_app(*, transport: httpx.AsyncBaseTransport | None = None) -> FastAPI:
    app = FastAPI(
        title="Real Debrid Vault",
        version="2.0.0",
        lifespan=partial(lifespan, transport=transport),
        openapi_url="/api/openapi.json",
        docs_url=None,
        redoc_url=None,
    )
    handler = install_error_handlers(app)
    app.add_middleware(LocalAccessMiddleware, handler=handler)
    app.add_middleware(RequestContextMiddleware)

    for module in (auth, connections, health, media, playback, sync):
        app.include_router(module.router)
    return app


app = create_app()
