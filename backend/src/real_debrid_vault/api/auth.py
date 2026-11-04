"""
api/auth.py — Real-Debrid OAuth device flow endpoints.

Flow:
  1. POST /api/auth/rd/connect        → get device_code + user_code
  2. User visits verification_url     → enters user_code on RD website
  3. GET  /api/auth/rd/status         → poll until approved, then exchange + store
  4. GET  /api/auth/rd/me             → check connection status + account info
  5. DELETE /api/auth/rd              → disconnect (delete RDConnection row)

Reference: real-debrid-manager/src/lib/auth.ts (public client_id = X245A4XAIBGVM)
"""
from datetime import datetime, timedelta, timezone
from typing import Annotated, Optional

import httpx
import structlog
from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel
from sqlmodel import Session, select

from real_debrid_vault.config import get_settings
from real_debrid_vault.database import get_session
from real_debrid_vault.models import RDConnection

router   = APIRouter(prefix="/api/auth/rd", tags=["auth"])
logger   = structlog.get_logger(__name__)
settings = get_settings()

RD_OAUTH_BASE = "https://api.real-debrid.com/oauth/v2"
RD_API_BASE   = "https://api.real-debrid.com/rest/1.0"

DbSession = Annotated[Session, Depends(get_session)]


# ── Response shapes ───────────────────────────────────────────────────────────

class DeviceCodeResponse(BaseModel):
    device_code:           str
    user_code:             str
    verification_url:      str
    direct_verification_url: str
    expires_in:            int
    interval:              int

class ConnectionStatus(BaseModel):
    connected:   bool
    rd_username: Optional[str] = None
    rd_email:    Optional[str] = None
    rd_avatar:   Optional[str] = None

class PollResponse(BaseModel):
    status:  str   # "pending" | "connected" | "expired"
    connection: Optional[ConnectionStatus] = None


# ── Helper: get active RDConnection ──────────────────────────────────────────

def get_active_connection(session: Session) -> Optional[RDConnection]:
    return session.exec(select(RDConnection).order_by(RDConnection.id.desc())).first()


def get_active_token(session: Session) -> Optional[str]:
    """Return best available access token: DB first, settings fallback."""
    conn = get_active_connection(session)
    if conn:
        return conn.access_token
    if settings.rd_api_token:
        return settings.rd_api_token
    return None


# ── Endpoints ─────────────────────────────────────────────────────────────────

@router.post("", summary="Initiate device flow — get user_code to show in UI")
async def initiate_connect() -> DeviceCodeResponse:
    """
    Step 1: Call RD device code endpoint with the public open-source client_id.
    Returns user_code + verification_url to display to the user.
    Poll GET /api/auth/rd/status?device_code=... every `interval` seconds.
    """
    async with httpx.AsyncClient() as client:
        r = await client.get(
            f"{RD_OAUTH_BASE}/device/code",
            params={"client_id": settings.rd_public_client_id, "new_credentials": "yes"},
            timeout=10,
        )
        r.raise_for_status()
        data = r.json()

    logger.info("auth.device_code_issued", user_code=data["user_code"])
    return DeviceCodeResponse(**data)


@router.get("/status", summary="Poll until user approves — then exchange + store tokens")
async def poll_status(device_code: str, session: DbSession) -> PollResponse:
    """
    Step 2 (polling): Check if the user has approved the device on RD website.
    Returns status="pending" until approved, then exchanges for tokens, stores
    in rd_connection table, and returns status="connected".
    Call this every `interval` seconds (RD default: 5s).
    """
    async with httpx.AsyncClient() as client:
        # Try to get per-device credentials
        creds_r = await client.get(
            f"{RD_OAUTH_BASE}/device/credentials",
            params={"client_id": settings.rd_public_client_id, "code": device_code},
            timeout=10,
        )

        if creds_r.status_code == 400:
            err = creds_r.json().get("error", "")
            if err == "authorization_pending":
                return PollResponse(status="pending")
            if err in ("expired_token", "bad_verification_code"):
                return PollResponse(status="expired")
            raise HTTPException(400, f"RD error: {err}")

        creds_r.raise_for_status()
        creds = creds_r.json()   # {client_id, client_secret}

        # Exchange device credentials for access + refresh tokens
        token_r = await client.post(
            f"{RD_OAUTH_BASE}/token",
            data={
                "client_id":     creds["client_id"],
                "client_secret": creds["client_secret"],
                "code":          device_code,
                "grant_type":    "http://oauth.net/grant_type/device/1.0",
            },
            timeout=10,
        )
        token_r.raise_for_status()
        tokens = token_r.json()   # {access_token, expires_in, token_type, refresh_token}

        # Fetch RD account info
        user_r = await client.get(
            f"{RD_API_BASE}/user",
            headers={"Authorization": f"Bearer {tokens['access_token']}"},
            timeout=10,
        )
        user_r.raise_for_status()
        user = user_r.json()

    # Store in DB — replace any existing connection
    existing = get_active_connection(session)
    if existing:
        session.delete(existing)
        session.flush()

    expires_at = datetime.now(timezone.utc) + timedelta(seconds=tokens.get("expires_in", 3600))
    conn = RDConnection(
        client_id     = creds["client_id"],
        client_secret = creds["client_secret"],
        access_token  = tokens["access_token"],
        refresh_token = tokens["refresh_token"],
        expires_at    = expires_at,
        rd_username   = user.get("username"),
        rd_email      = user.get("email"),
        rd_avatar     = user.get("avatar"),
    )
    session.add(conn)
    session.commit()

    logger.info("auth.connected", username=conn.rd_username, email=conn.rd_email)
    return PollResponse(
        status="connected",
        connection=ConnectionStatus(
            connected   = True,
            rd_username = conn.rd_username,
            rd_email    = conn.rd_email,
            rd_avatar   = conn.rd_avatar,
        ),
    )


@router.get("/me", summary="Check connection status + account info")
def get_me(session: DbSession) -> ConnectionStatus:
    conn = get_active_connection(session)
    if not conn and not settings.rd_api_token:
        return ConnectionStatus(connected=False)
    return ConnectionStatus(
        connected   = True,
        rd_username = conn.rd_username if conn else None,
        rd_email    = conn.rd_email    if conn else None,
        rd_avatar   = conn.rd_avatar   if conn else None,
    )


@router.post("/refresh", summary="Refresh the access token using refresh_token")
async def refresh_token(session: DbSession) -> dict:
    """Refresh the access token. Called automatically before it expires."""
    conn = get_active_connection(session)
    if not conn:
        raise HTTPException(404, "No active Real-Debrid connection")

    async with httpx.AsyncClient() as client:
        r = await client.post(
            f"{RD_OAUTH_BASE}/token",
            data={
                "client_id":     conn.client_id,
                "client_secret": conn.client_secret,
                "code":          conn.refresh_token,
                "grant_type":    "http://oauth.net/grant_type/device/1.0",
            },
            timeout=10,
        )
        r.raise_for_status()
        tokens = r.json()

    conn.access_token = tokens["access_token"]
    conn.expires_at   = datetime.now(timezone.utc) + timedelta(seconds=tokens.get("expires_in", 3600))
    if tokens.get("refresh_token"):
        conn.refresh_token = tokens["refresh_token"]
    conn.updated_at   = datetime.now(timezone.utc)
    session.add(conn)
    session.commit()

    logger.info("auth.token_refreshed", username=conn.rd_username)
    return {"ok": True}


@router.delete("", summary="Disconnect Real-Debrid account")
def disconnect(session: DbSession) -> dict:
    conn = get_active_connection(session)
    if conn:
        session.delete(conn)
        session.commit()
        logger.info("auth.disconnected", username=conn.rd_username)
    return {"ok": True}
