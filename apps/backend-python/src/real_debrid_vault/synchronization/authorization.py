"""Connection tokens with shared refresh/CAS rules and native sync/async HTTP adapters."""

from collections.abc import Awaitable, Callable
from datetime import UTC, datetime, timedelta
from uuid import UUID

import httpx
from pydantic import BaseModel, Field, SecretStr
from sqlalchemy import Engine, select
from sqlalchemy.orm import Session
from starlette.concurrency import run_in_threadpool

from real_debrid_vault.errors import AppError, ProviderError
from real_debrid_vault.providers.http import decode, request_once, request_once_sync
from real_debrid_vault.providers.real_debrid import GRANT, OAUTH, TorrentInfo, torrent_info
from real_debrid_vault.synchronization.contracts import ConnectionSpec, Value
from real_debrid_vault.synchronization.models import DebridConnection


class RealDebridCredentials(Value):
    access_token: SecretStr
    refresh_token: SecretStr | None = None
    client_id: str | None = None
    client_secret: SecretStr | None = None

    def storage(self) -> dict[str, str]:
        return {
            name: value.get_secret_value() if isinstance(value, SecretStr) else value
            for name, value in self
            if value is not None
        }


class TokenResponse(BaseModel):
    access_token: SecretStr
    refresh_token: SecretStr | None = None
    expires_in: int = Field(gt=0)
    token_type: str | None = None


class TokenStore:
    def __init__(self, engine: Engine):
        self.engine = engine

    def _read(self, connection_id: UUID, generation: UUID) -> tuple[RealDebridCredentials, datetime | None]:
        with Session(self.engine) as session:
            row = session.get(DebridConnection, connection_id)
            if row is None or row.credentials is None or row.generation != generation:
                raise AppError("connection_changed", "Connection authorization changed")
            return RealDebridCredentials.model_validate(row.credentials), row.expires_at

    @staticmethod
    def _usable(
        credentials: RealDebridCredentials, expires: datetime | None, rejected: str | None
    ) -> str | None:
        token = credentials.access_token.get_secret_value()
        if rejected is not None and rejected != token:
            return token
        if rejected is None and (expires is None or expires > datetime.now(UTC) + timedelta(minutes=1)):
            return token
        return None

    @staticmethod
    def _refresh_data(credentials: RealDebridCredentials) -> dict[str, str]:
        if not credentials.refresh_token or not credentials.client_id or not credentials.client_secret:
            raise AppError("reconnect_required", "Reconnect this Real-Debrid account")
        return {
            "client_id": credentials.client_id,
            "client_secret": credentials.client_secret.get_secret_value(),
            "code": credentials.refresh_token.get_secret_value(),
            "grant_type": GRANT,
        }

    def _accept_refresh(
        self,
        connection_id: UUID,
        generation: UUID,
        credentials: RealDebridCredentials,
        response: httpx.Response,
    ) -> str:
        if response.status_code in {400, 401, 403}:
            current, _ = self._read(connection_id, generation)
            if current.access_token != credentials.access_token:
                return current.access_token.get_secret_value()
            raise AppError("reconnect_required", "Reconnect this Real-Debrid account")
        tokens = decode(response, "Real-Debrid", TokenResponse)
        with Session(self.engine) as session, session.begin():
            row = session.scalar(
                select(DebridConnection).where(DebridConnection.id == connection_id).with_for_update()
            )
            if row is None or row.credentials is None or row.generation != generation:
                raise AppError("connection_changed", "Connection authorization changed during refresh")
            current = RealDebridCredentials.model_validate(row.credentials)
            if current.access_token != credentials.access_token:
                return current.access_token.get_secret_value()
            updated = credentials.model_copy(
                update={
                    "access_token": tokens.access_token,
                    "refresh_token": tokens.refresh_token or credentials.refresh_token,
                }
            )
            row.credentials = updated.storage()
            row.expires_at = datetime.now(UTC) + timedelta(seconds=tokens.expires_in)
            return tokens.access_token.get_secret_value()


class Authorization(TokenStore):
    def __init__(self, engine: Engine, http: httpx.AsyncClient):
        super().__init__(engine)
        self.http = http

    async def token(self, connection_id: UUID, generation: UUID, *, rejected: str | None = None) -> str:
        credentials, expires = await run_in_threadpool(self._read, connection_id, generation)
        usable = self._usable(credentials, expires, rejected)
        if usable is not None:
            return usable
        response = await request_once(
            self.http, "Real-Debrid", "POST", f"{OAUTH}/token", data=self._refresh_data(credentials)
        )
        return await run_in_threadpool(self._accept_refresh, connection_id, generation, credentials, response)

    async def authorized[T](self, connection: ConnectionSpec, operation: Callable[[str], Awaitable[T]]) -> T:
        token = await self.token(connection.connection_id, connection.generation)
        try:
            return await operation(token)
        except ProviderError as exc:
            if exc.upstream_status != 401:
                raise
        return await operation(
            await self.token(connection.connection_id, connection.generation, rejected=token)
        )

    async def torrent_info(self, connection: ConnectionSpec, source_id: str) -> TorrentInfo:
        return await self.authorized(connection, lambda token: torrent_info(self.http, token, source_id))


class SyncAuthorization(TokenStore):
    def __init__(self, engine: Engine, http: httpx.Client):
        super().__init__(engine)
        self.http = http

    def token(self, connection_id: UUID, generation: UUID, *, rejected: str | None = None) -> str:
        credentials, expires = self._read(connection_id, generation)
        usable = self._usable(credentials, expires, rejected)
        if usable is not None:
            return usable
        response = request_once_sync(
            self.http, "Real-Debrid", "POST", f"{OAUTH}/token", data=self._refresh_data(credentials)
        )
        return self._accept_refresh(connection_id, generation, credentials, response)
