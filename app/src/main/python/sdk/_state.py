from __future__ import annotations

import asyncio
import inspect
import json
import threading
import traceback
from collections.abc import Iterator
from contextlib import contextmanager, suppress
from contextvars import ContextVar
from dataclasses import dataclass
from typing import Any, Self

from .errors import ServicePaused, raise_for_error


@dataclass(frozen=True)
class CallScope:
    owner_id: str = "default"
    module_id: str | None = None
    session_id: str | None = None
    cmd: str = ""
    chat: Any = None
    expected_package: str | None = None
    adapter_mode: bool = False
    read_only: bool = False


_DEFAULT_SCOPE = CallScope()
_bridge: Any = None
_root_dir: str = ""
_current_scope: ContextVar[CallScope | None] = ContextVar("rei_scope", default=None)
_loop: asyncio.AbstractEventLoop | None = None
_pause_event: asyncio.Event | None = None
_pause_event_loop: asyncio.AbstractEventLoop | None = None
_paused_flag = False
_pause_synced = False
_thread_pause = threading.Event()


def configure(bridge: Any, root_dir: str) -> None:
    global _bridge, _root_dir, _pause_synced, _paused_flag
    _bridge = bridge
    _root_dir = root_dir
    _paused_flag = False
    _pause_synced = False
    _thread_pause.clear()
    _sync_async_pause_event(False)


def set_loop(loop: asyncio.AbstractEventLoop | None) -> None:
    global _loop, _pause_event, _pause_event_loop
    _loop = loop
    if loop is not None:
        _pause_event = asyncio.Event()
        _pause_event_loop = loop
        if _paused_flag:
            _pause_event.set()
    else:
        _pause_event = None
        _pause_event_loop = None


def _get_pause_event() -> asyncio.Event:
    global _pause_event, _pause_event_loop
    running = asyncio.get_running_loop()
    if _pause_event is None or _pause_event_loop is not running:
        _pause_event = asyncio.Event()
        _pause_event_loop = running
        if _paused_flag:
            _pause_event.set()
    return _pause_event


def _sync_async_pause_event(paused: bool) -> None:
    ev = _pause_event
    ev_loop = _pause_event_loop
    if ev is None or ev_loop is None:
        return

    def _apply() -> None:
        if paused:
            ev.set()
        else:
            ev.clear()

    try:
        running = asyncio.get_running_loop()
    except RuntimeError:
        running = None
    if running is ev_loop:
        _apply()
    else:
        try:
            ev_loop.call_soon_threadsafe(_apply)
        except RuntimeError:
            pass


def set_paused(paused: bool) -> None:
    global _pause_synced, _paused_flag
    _pause_synced = True
    _paused_flag = bool(paused)
    if _paused_flag:
        _thread_pause.set()
    else:
        _thread_pause.clear()
    _sync_async_pause_event(_paused_flag)


def is_paused_cached() -> bool:
    """Non-blocking cached pause check safe for sync properties (updated on every set_paused frame)."""
    if _paused_flag:
        return True
    bridge = _bridge
    if bridge is not None and hasattr(bridge, "paused_cache"):
        cached = bridge.paused_cache
        if cached is not None:
            return bool(cached)
    return False


async def is_paused() -> bool:
    if _paused_flag:
        return True
    if _pause_synced:
        return False
    bridge = get_bridge()
    if hasattr(bridge, "is_paused"):
        return bool(await bridge.is_paused())
    res = bridge.isPaused()
    if inspect.isawaitable(res):
        return bool(await res)
    return bool(res)


async def wait_for_pause(timeout_s: float, slice_s: float = 0.1) -> bool:
    """Suspend for `timeout_s` at 0% CPU or return True immediately when paused."""
    if timeout_s <= 0:
        return await is_paused()
    if _pause_synced:
        ev = _get_pause_event()
        if ev.is_set():
            return True
        try:
            await asyncio.wait_for(ev.wait(), timeout=timeout_s)
            return True
        except TimeoutError:
            return ev.is_set()
    remaining = timeout_s
    while remaining > 0:
        if await is_paused():
            return True
        chunk = min(remaining, slice_s)
        await asyncio.sleep(chunk)
        remaining -= chunk
    return await is_paused()


def get_bridge() -> Any:
    if _bridge is None:
        raise ServicePaused(action="bridge", reason="bridge_not_initialized")
    return _bridge


def get_root_dir() -> str:
    return _root_dir


def get_scope() -> CallScope:
    scope = _current_scope.get()
    return scope if scope is not None else _DEFAULT_SCOPE


def invoke_nowait(method_name: str, *args: Any) -> None:
    """Fire-and-forget bridge call (safe from sync, async, and worker threads)."""
    bridge = get_bridge()
    if hasattr(bridge, "call_nowait"):
        bridge.call_nowait(method_name, *args)
        return
    getattr(bridge, method_name)(*args)


@contextmanager
def use_scope(scope: CallScope, *, clear_refs: bool = False) -> Iterator[CallScope]:
    token = _current_scope.set(scope)
    try:
        yield scope
    finally:
        _current_scope.reset(token)
        if clear_refs:
            with suppress(ServicePaused, RuntimeError, OSError):
                invoke_nowait("clearRefs", scope.owner_id)


def format_error_json(
    exc: BaseException,
    *,
    include_err_type: bool = False,
    trace: str | None = None,
    max_trace_chars: int = 16000,
) -> str:
    """Standard JSON error payload for dispatcher, loader, and notification callbacks."""
    full_trace = trace if trace is not None else traceback.format_exc()
    payload: dict[str, Any] = {
        "ok": False,
        "code": getattr(exc, "code", "runtime_error"),
        "error": f"{type(exc).__name__}: {exc}",
        "trace": full_trace[-max_trace_chars:],
    }
    if include_err_type:
        payload["err_type"] = type(exc).__name__
    return json.dumps(payload, ensure_ascii=False)


async def call_raw(method_name: str, *args: Any, action: str = "") -> dict[str, Any]:
    bridge = get_bridge()
    if hasattr(bridge, "call") and callable(bridge.call):
        raw = await bridge.call(method_name, *args)
    else:
        res = getattr(bridge, method_name)(*args)
        raw = await res if inspect.isawaitable(res) else res
    if raw is None:
        return {"ok": False, "code": "action_failed", "reason": "empty_response"}
    if isinstance(raw, dict):
        return raw
    return json.loads(raw)


async def invoke(
    method_name: str,
    *args: Any,
    action: str = "",
    check_paused: bool = False,
) -> Any:
    """Single async bridge invocation path: checks pause when requested and always raises SdkError."""
    scope = get_scope()
    act = action or method_name
    if check_paused and await is_paused():
        raise ServicePaused(action=act, cmd=scope.cmd, chat=scope.chat)
    payload = await call_raw(method_name, *args, action=act)
    if payload.get("ok"):
        return payload.get("data")
    raise_for_error(
        code=str(payload.get("code") or "action_failed"),
        action=act,
        cmd=scope.cmd,
        chat=scope.chat,
        reason=str(payload.get("reason") or payload.get("code") or "failed"),
    )
    return None


LEASE_PING_INTERVAL_S = 2.0


class LeasedHandle:
    """Shared async base class for long-running helper handles with a periodic lease ping.

    Subclasses (`DisplayHandle`, `OverlayHandle`, ...) implement `_on_close()` and call
    `_ensure_heartbeat()` when active. When `leased=False`, no background ping runs.
    """

    def __init__(
        self,
        lease_kind: str,
        lease_key: str,
        *,
        leased: bool = True,
        ping_interval_s: float = LEASE_PING_INTERVAL_S,
    ) -> None:
        self._lease_kind = lease_kind
        self._lease_key = lease_key
        self._leased = leased
        self._ping_interval_s = ping_interval_s
        self._closed = False
        self._heartbeat_task: asyncio.Task[None] | None = None

    def _ensure_heartbeat(self) -> None:
        if not self._leased or self._closed:
            return
        if self._heartbeat_task is not None and not self._heartbeat_task.done():
            return
        try:
            loop = asyncio.get_running_loop()
        except RuntimeError:
            return
        invoke_nowait("leasePing", self._lease_kind, self._lease_key)
        self._heartbeat_task = loop.create_task(self._heartbeat_loop())

    async def _heartbeat_loop(self) -> None:
        pause_ev = _get_pause_event()
        try:
            while not self._closed and not pause_ev.is_set():
                await asyncio.sleep(self._ping_interval_s)
                if self._closed or pause_ev.is_set():
                    break
                invoke_nowait("leasePing", self._lease_kind, self._lease_key)
        except asyncio.CancelledError:
            pass

    def _stop_heartbeat(self) -> None:
        task = self._heartbeat_task
        self._heartbeat_task = None
        if task is not None and not task.done():
            task.cancel()

    async def _on_close(self) -> None:
        """Subclass hook to tear down the Kotlin-side resource."""

    async def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        self._stop_heartbeat()
        await self._on_close()

    async def __aenter__(self) -> Self:
        self._ensure_heartbeat()
        return self

    async def __aexit__(self, *_exc: object) -> None:
        await self.close()
