"""Application failures, independent of HTTP responses and Temporal exceptions."""

from sqlalchemy.exc import DBAPIError, OperationalError, SQLAlchemyError
from sqlalchemy.exc import TimeoutError as PoolTimeoutError


class AppError(Exception):
    def __init__(self, code: str, message: str, *, retryable: bool = False):
        super().__init__(message)
        self.code = code
        self.retryable = retryable


class ProviderError(AppError):
    def __init__(self, provider: str, status: int | None = None):
        self.upstream_status = status
        retryable = status is None or status == 429 or status >= 500
        key = provider.casefold().replace("-", "_")
        super().__init__(
            f"{key}_unavailable",
            f"{provider} is temporarily unavailable" if retryable else f"{provider} rejected the request",
            retryable=retryable,
        )


def database_unavailable(exc: SQLAlchemyError) -> bool:
    """Recognize connection/resource failures and transient PostgreSQL transaction failures.

    A malformed SQL statement or violated constraint is not a database outage.
    psycopg connection failures can lack SQLSTATE; server errors carry one.
    """
    if isinstance(exc, PoolTimeoutError):
        return True
    if not isinstance(exc, DBAPIError):
        return False
    state = getattr(exc.orig, "sqlstate", None)
    return (
        exc.connection_invalidated
        or (state is None and isinstance(exc, OperationalError))
        or (isinstance(state, str) and state.startswith(("08", "53")))
        or state in {"40001", "40P01", "55P03", "57P01", "57P02", "57P03"}
    )
