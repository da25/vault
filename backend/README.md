# Vault backend

FastAPI/Pydantic, SQLAlchemy 2, psycopg 3, PostgreSQL 18, Alembic, Temporal, PydanticAI,
HTTPX and structlog. Follow the [project setup guide](../README.md).

- `api/` translates HTTP and exposes connections, synchronization, read-only media and playback.
- `synchronization/` owns provider inventory, authorization and guarded PostgreSQL transactions.
- `temporal/` orchestrates parent/child Workflows and replaceable Activity Workers.
- `identification/` owns one disposable AI/tool attempt and validated final identity selection.
- `providers/` validates upstream payloads and centralizes transport/observable exchanges.
- `media/` projects stored media and connected entries for the UI.
- `playback.py` resolves selected files and issues short-lived generation-bound playback grants.

Alembic owns the four-table schema. Provider/model calls hold no SQL write transactions.
Synchronization rejects obsolete writes using connection generation, sync epoch and scan attempt.
Only a complete successful source scan deletes missing entries. Failed identification is retried
on a later requested sync. No regular-expression title parser or video-inspection executable is used.

Device-login attempts and playback grants use API-process memory. Multi-user/stateless hosting
requires separate work; the local Temporal development server is not a production deployment.
