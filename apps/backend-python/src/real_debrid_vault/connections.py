"""Authorized debrid accounts and the short-lived Real-Debrid device login flow."""

import asyncio
import secrets
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from time import monotonic
from typing import Literal
from uuid import UUID

import httpx
from pydantic import AnyHttpUrl, BaseModel, Field
from sqlalchemy import delete, func, select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session
from starlette.concurrency import run_in_threadpool

from real_debrid_vault.config import get_settings
from real_debrid_vault.database import engine
from real_debrid_vault.errors import AppError, ProviderError
from real_debrid_vault.providers.http import decode, request_once
from real_debrid_vault.providers.real_debrid import GRANT, OAUTH, REST, bearer
from real_debrid_vault.synchronization.authorization import (
    RealDebridCredentials,
    TokenResponse,
)
from real_debrid_vault.synchronization.contracts import Value
from real_debrid_vault.synchronization.models import DebridConnection, DebridEntry, Provider

PollStatus = Literal["pending", "expired", "connected"]


class ConnectionRead(Value):
    id: UUID
    provider: Provider
    account_id: str
    username: str | None


class DeviceCode(BaseModel):
    device_code: str
    user_code: str
    verification_url: AnyHttpUrl
    expires_in: int = Field(gt=0, le=3600)
    interval: int = Field(gt=0, le=60)


class DeviceCredentials(BaseModel):
    client_id: str
    client_secret: str


class User(BaseModel):
    id: int = Field(gt=0)
    username: str


@dataclass
class Attempt:
    device: DeviceCode
    expires: float
    next_poll: float


def connected(session: Session) -> list[ConnectionRead]:
    return [
        ConnectionRead.model_validate(c, from_attributes=True)
        for c in session.scalars(
            select(DebridConnection)
            .where(DebridConnection.credentials.is_not(None))
            .order_by(DebridConnection.id)
        )
    ]


def save_connection(user: User, credentials: RealDebridCredentials, expires_at: datetime | None) -> UUID:
    with Session(engine) as session, session.begin():
        statement = insert(DebridConnection).values(
            provider="real_debrid",
            account_id=str(user.id),
            username=user.username,
            credentials=credentials.storage(),
            expires_at=expires_at,
        )
        return session.scalars(
            statement.on_conflict_do_update(
                constraint="uq_debrid_connection_account",
                set_={
                    "username": user.username,
                    "credentials": credentials.storage(),
                    "expires_at": expires_at,
                    "generation": func.uuidv7(),
                },
            ).returning(DebridConnection.id)
        ).one()


def disconnect(connection_id: UUID) -> None:
    with Session(engine) as session, session.begin():
        row = session.scalar(
            select(DebridConnection).where(DebridConnection.id == connection_id).with_for_update()
        )
        if row is None:
            raise AppError("connection_not_found", "Connection does not exist")
        # Retain the account identity; revoke credentials and remove its inventory.
        row.generation = session.scalars(select(func.uuidv7())).one()
        row.credentials = None
        row.expires_at = None
        session.execute(delete(DebridEntry).where(DebridEntry.connection_id == connection_id))


class DeviceAuthorization:
    def __init__(self, http: httpx.AsyncClient):
        self.http = http
        self.attempts: dict[str, Attempt] = {}
        self.lock = asyncio.Lock()

    async def start(self) -> tuple[str, DeviceCode]:
        async with self.lock:
            now = monotonic()
            self.attempts = {key: value for key, value in self.attempts.items() if value.expires > now}
            if len(self.attempts) >= 8:
                raise AppError("too_many_attempts", "Too many pending login attempts")
            response = await request_once(
                self.http,
                "Real-Debrid",
                "GET",
                f"{OAUTH}/device/code",
                params={"client_id": get_settings().rd_public_client_id, "new_credentials": "yes"},
            )
            device = decode(response, "Real-Debrid", DeviceCode)
            if device.verification_url.scheme != "https" or device.verification_url.host not in {
                "real-debrid.com",
                "www.real-debrid.com",
            }:
                raise ProviderError("Real-Debrid", 400)
            key = secrets.token_urlsafe(24)
            self.attempts[key] = Attempt(device, now + device.expires_in, now + device.interval)
            return key, device

    async def poll(self, key: str) -> PollStatus:
        async with self.lock:
            attempt = self.attempts.get(key)
            if attempt is None or monotonic() >= attempt.expires:
                self.attempts.pop(key, None)
                return "expired"
            if monotonic() < attempt.next_poll:
                return "pending"
            attempt.next_poll = monotonic() + attempt.device.interval
            response = await request_once(
                self.http,
                "Real-Debrid",
                "GET",
                f"{OAUTH}/device/credentials",
                params={"client_id": get_settings().rd_public_client_id, "code": attempt.device.device_code},
            )
            if response.status_code == 403:
                return "pending"
            if response.status_code == 400:
                try:
                    body = response.json()
                except ValueError:
                    raise ProviderError("Real-Debrid", 400) from None
                error = body.get("error") if isinstance(body, dict) else None
                if error in {"authorization_pending", "slow_down"}:
                    if error == "slow_down":
                        attempt.next_poll += 5
                    return "pending"
                if error in {"expired_token", "bad_verification_code", "access_denied"}:
                    self.attempts.pop(key, None)
                    return "expired"
            device_credentials = decode(response, "Real-Debrid", DeviceCredentials)
            response = await request_once(
                self.http,
                "Real-Debrid",
                "POST",
                f"{OAUTH}/token",
                data={
                    **device_credentials.model_dump(),
                    "code": attempt.device.device_code,
                    "grant_type": GRANT,
                },
            )
            tokens = decode(response, "Real-Debrid", TokenResponse)
            if tokens.refresh_token is None:
                raise ProviderError("Real-Debrid", 400)
            response = await request_once(
                self.http,
                "Real-Debrid",
                "GET",
                f"{REST}/user",
                headers=bearer(tokens.access_token.get_secret_value()),
            )
            user = decode(response, "Real-Debrid", User)
            credentials = RealDebridCredentials(
                access_token=tokens.access_token,
                refresh_token=tokens.refresh_token,
                client_id=device_credentials.client_id,
                client_secret=device_credentials.client_secret,
            )
            await run_in_threadpool(
                save_connection, user, credentials, datetime.now(UTC) + timedelta(seconds=tokens.expires_in)
            )
            self.attempts.pop(key, None)
            return "connected"

    async def cancel(self, key: str) -> None:
        async with self.lock:
            self.attempts.pop(key, None)

    async def import_configured_token(self) -> None:
        token = get_settings().rd_api_token.get_secret_value()
        if not token:
            return

        def any_connected():
            with Session(engine) as session:
                return bool(connected(session))

        if await run_in_threadpool(any_connected):
            return
        response = await request_once(self.http, "Real-Debrid", "GET", f"{REST}/user", headers=bearer(token))
        user = decode(response, "Real-Debrid", User)
        await run_in_threadpool(save_connection, user, RealDebridCredentials(access_token=token), None)
