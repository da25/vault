from uuid import UUID

from fastapi import APIRouter

from real_debrid_vault.api.deps import DbSession
from real_debrid_vault.connections import ConnectionRead, connected, disconnect

router = APIRouter(prefix="/api/connections", tags=["connections"])


@router.get("")
def list_connections(session: DbSession) -> list[ConnectionRead]:
    return connected(session)


@router.delete("/{connection_id}", status_code=204)
def disconnect_account(connection_id: UUID) -> None:
    disconnect(connection_id)
