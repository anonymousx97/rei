"""Structured Python logging bridged into Kotlin's in-RAM LogBuffer.

Plugins can log directly with:
    sdk.log.info("hello")
    sdk.log.debug("details %s", x)
    sdk.log.warning("careful")
    sdk.log.error("failed")
    sdk.log.exception("boom")

All records are forwarded asynchronously over the existing RPC channel (never disk)
with DEBUG records and exception tracebacks flagged `verbose=True` so Console can
toggle Verbose retroactively without reproducing failures.
"""

from __future__ import annotations

import logging
import traceback

from . import _state
from .errors import ServicePaused

LOGGER_NAME = "rei"


class _HostBridgeLogHandler(logging.Handler):
    def emit(self, record: logging.LogRecord) -> None:
        try:
            _state.get_bridge()
        except ServicePaused:
            return
        try:
            scope = _state.get_scope()
            if record.name == LOGGER_NAME:
                name = ""
            else:
                name = record.name.removeprefix(f"{LOGGER_NAME}.")
            tag = name or scope.module_id or record.module or "Py"

            caller = f"{record.module}.{record.funcName}:{record.lineno}"
            msg = (
                f"{record.getMessage()} ({caller})"
                if record.levelno < logging.INFO or record.exc_info
                else record.getMessage()
            )
            verbose = record.levelno < logging.INFO
            trace = "".join(traceback.format_exception(*record.exc_info)).rstrip() if record.exc_info else None
            _state.invoke_nowait("logRecord", str(tag)[:32], record.levelname, str(msg)[:2000], bool(verbose), trace)
        except Exception:  # noqa: BLE001 — logging must never raise into plugin code
            return


def install() -> logging.Logger:
    """Ensure the shared `rei` logger has exactly one HostBridge handler attached."""
    logger = logging.getLogger(LOGGER_NAME)
    logger.setLevel(logging.DEBUG)
    logger.propagate = False
    if not any(isinstance(h, _HostBridgeLogHandler) for h in logger.handlers):
        logger.addHandler(_HostBridgeLogHandler(level=logging.DEBUG))
    return logger


def get_logger(name: str | None = None) -> logging.Logger:
    """Return the shared `rei` logger or a named child inheriting the HostBridge handler."""
    install()
    if not name or name == LOGGER_NAME:
        return logging.getLogger(LOGGER_NAME)
    return logging.getLogger(f"{LOGGER_NAME}.{name}")


log: logging.Logger = install()
