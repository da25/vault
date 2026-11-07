from fastapi import APIRouter
from pydantic import BaseModel, Field

from real_debrid_vault.api.deps import DeviceDep
from real_debrid_vault.connections import PollStatus

router = APIRouter(prefix="/api/auth", tags=["connection"])


class DeviceAttempt(BaseModel):
    attempt: str
    user_code: str
    verification_url: str
    expires_in: int
    interval: int


class PollInput(BaseModel):
    attempt: str = Field(min_length=16, max_length=100)


@router.post("/device")
async def start(connection: DeviceDep) -> DeviceAttempt:
    key, device = await connection.start()
    return DeviceAttempt(
        attempt=key,
        user_code=device.user_code,
        verification_url=str(device.verification_url),
        expires_in=device.expires_in,
        interval=device.interval,
    )


@router.post("/device/poll")
async def poll(body: PollInput, connection: DeviceDep) -> PollStatus:
    return await connection.poll(body.attempt)


@router.delete("/device", status_code=204)
async def cancel(body: PollInput, connection: DeviceDep) -> None:
    await connection.cancel(body.attempt)
