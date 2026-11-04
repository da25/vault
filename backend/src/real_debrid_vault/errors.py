"""
errors.py — Application-specific exception types.

Raise these in route handlers and services; the global error handlers in
middleware/error_handler.py convert them to clean JSON responses with correct
HTTP status codes and error_code slugs.
"""
from __future__ import annotations
from dataclasses import dataclass, field


@dataclass
class AppError(Exception):
    """Base for all application errors. Carries HTTP status + error_code."""
    message:    str
    error_code: str
    status:     int
    detail:     dict = field(default_factory=dict)

    def __init__(self, message: str, *, error_code: str, status: int, **detail: object):
        self.message    = message
        self.error_code = error_code
        self.status     = status
        self.detail     = dict(detail)
        super().__init__(message)

    def to_dict(self) -> dict:
        body: dict = {"error": self.message, "error_code": self.error_code}
        if self.detail:
            body["detail"] = self.detail
        return body


class RDAuthError(AppError):
    """Real-Debrid token missing, expired, or rejected (401/403)."""
    def __init__(self, message: str = "Real-Debrid not connected or token expired", **detail: object):
        super().__init__(message, error_code="rd_auth_error", status=401, **detail)


class RDAPIError(AppError):
    """Real-Debrid API call failed for a non-auth reason."""
    def __init__(self, message: str = "Real-Debrid API error", **detail: object):
        super().__init__(message, error_code="rd_api_error", status=502, **detail)


class TMDBError(AppError):
    """TMDB API call failed."""
    def __init__(self, message: str = "TMDB API error", **detail: object):
        super().__init__(message, error_code="tmdb_error", status=502, **detail)


class OllamaError(AppError):
    """LLM call failed — timeout, connection refused, bad output."""
    def __init__(self, message: str = "LLM service unavailable or failed", **detail: object):
        super().__init__(message, error_code="ollama_error", status=503, **detail)


class SyncInProgressError(AppError):
    """A sync operation is already running."""
    def __init__(self, message: str = "Sync already in progress", **detail: object):
        super().__init__(message, error_code="sync_in_progress", status=409, **detail)


class EntryNotFoundError(AppError):
    """Movie, entry, or version not found."""
    def __init__(self, message: str = "Not found", **detail: object):
        super().__init__(message, error_code="not_found", status=404, **detail)
