from dataclasses import dataclass
from typing import Annotated, cast

import httpx
from fastapi import Depends, Request
from sqlalchemy.orm import Session
from temporalio.client import Client

from real_debrid_vault.connections import DeviceAuthorization
from real_debrid_vault.database import get_session
from real_debrid_vault.playback import Tickets
from real_debrid_vault.synchronization.authorization import Authorization
from real_debrid_vault.synchronization.repository import SyncRepository
from real_debrid_vault.temporal.client import TemporalSettings

DbSession = Annotated[Session, Depends(get_session)]


@dataclass(frozen=True)
class Services:
    http: httpx.AsyncClient
    device_authorization: DeviceAuthorization
    authorization: Authorization
    tickets: Tickets
    temporal: Client
    repository: SyncRepository
    temporal_settings: TemporalSettings


def services(request: Request) -> Services:
    return cast(Services, request.app.state.services)


ServicesDep = Annotated[Services, Depends(services)]


def device_authorization(resources: ServicesDep) -> DeviceAuthorization:
    return resources.device_authorization


DeviceDep = Annotated[DeviceAuthorization, Depends(device_authorization)]
