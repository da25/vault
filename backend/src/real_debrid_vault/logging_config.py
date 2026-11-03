"""
logging_config.py — structured logging setup via structlog.

Features:
  - ConsoleRenderer on TTY (pretty, coloured), JSONRenderer otherwise
  - Per-run timestamped log file always written as JSON to ~/.logs/
  - Request IDs bound via contextvars for full request traceability
  - stdlib logging routed through structlog (captures uvicorn, sqlalchemy, etc.)

Usage:
    from real_debrid_vault.logging_config import setup_logging, get_logger
    log_file = setup_logging()          # call once at startup
    logger = get_logger(__name__)       # per-module logger
"""
import logging
import sys
import uuid
from datetime import datetime
from pathlib import Path

import structlog

LOG_DIR = Path.home() / ".logs"
_LOG_FILE: Path | None = None


def setup_logging() -> Path:
    """
    Configure structlog + stdlib logging.  Returns the log file path.

    Output:
      stdout  — ConsoleRenderer (TTY) or JSONRenderer (non-TTY / piped)
      file    — always JSONRenderer, timestamped per process invocation
    """
    LOG_DIR.mkdir(parents=True, exist_ok=True)
    run_ts  = datetime.now().strftime("%Y%m%d-%H%M%S")
    log_file = LOG_DIR / f"rdv-backend_{run_ts}.log"

    global _LOG_FILE
    _LOG_FILE = log_file

    # ── Shared processors (applied before rendering) ─────────────────────────
    shared = [
        structlog.contextvars.merge_contextvars,
        structlog.stdlib.add_log_level,
        structlog.stdlib.add_logger_name,
        structlog.processors.TimeStamper(fmt="iso"),
        structlog.processors.CallsiteParameterAdder(
            [
                structlog.processors.CallsiteParameter.FILENAME,
                structlog.processors.CallsiteParameter.LINENO,
                structlog.processors.CallsiteParameter.FUNC_NAME,
            ]
        ),
        structlog.processors.StackInfoRenderer(),
        structlog.processors.ExceptionRenderer(),
        structlog.stdlib.ProcessorFormatter.wrap_for_formatter,
    ]

    # ── structlog configuration ───────────────────────────────────────────────
    structlog.configure(
        processors=shared,
        logger_factory=structlog.stdlib.LoggerFactory(),
        wrapper_class=structlog.stdlib.BoundLogger,
        cache_logger_on_first_use=True,
    )

    # ── stdlib root logger ────────────────────────────────────────────────────
    root = logging.getLogger()
    root.setLevel(logging.DEBUG)
    root.handlers.clear()

    # console: pretty on TTY, JSON when piped/CI
    console_renderer = (
        structlog.dev.ConsoleRenderer(colors=True)
        if sys.stdout.isatty()
        else structlog.processors.JSONRenderer()
    )
    console_handler = logging.StreamHandler(sys.stdout)
    console_handler.setLevel(logging.INFO)
    console_handler.setFormatter(
        structlog.stdlib.ProcessorFormatter(
            processor=console_renderer,
            foreign_pre_chain=[
                structlog.contextvars.merge_contextvars,
                structlog.stdlib.add_log_level,
                structlog.stdlib.add_logger_name,
                structlog.processors.TimeStamper(fmt="iso"),
            ],
        )
    )

    # file: always JSON
    file_handler = logging.FileHandler(log_file, encoding="utf-8")
    file_handler.setLevel(logging.DEBUG)
    file_handler.setFormatter(
        structlog.stdlib.ProcessorFormatter(
            processor=structlog.processors.JSONRenderer(),
            foreign_pre_chain=[
                structlog.contextvars.merge_contextvars,
                structlog.stdlib.add_log_level,
                structlog.stdlib.add_logger_name,
                structlog.processors.TimeStamper(fmt="iso"),
                structlog.processors.CallsiteParameterAdder(
                    [
                        structlog.processors.CallsiteParameter.FILENAME,
                        structlog.processors.CallsiteParameter.LINENO,
                    ]
                ),
                structlog.processors.StackInfoRenderer(),
                structlog.processors.ExceptionRenderer(),
            ],
        )
    )

    root.addHandler(console_handler)
    root.addHandler(file_handler)

    # silence noisy third-party loggers
    for noisy in ("httpx", "httpcore", "hpack", "watchfiles"):
        logging.getLogger(noisy).setLevel(logging.WARNING)

    return log_file


def get_logger(name: str | None = None) -> structlog.stdlib.BoundLogger:
    return structlog.get_logger(name)


def generate_request_id() -> str:
    return str(uuid.uuid4())[:8]


def current_log_file() -> Path | None:
    return _LOG_FILE
