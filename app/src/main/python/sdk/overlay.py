from __future__ import annotations

import asyncio
import inspect
import json
import threading
import uuid
from collections.abc import Callable
from typing import Any

from . import _state
from .errors import ActionFailed, ServicePaused

_lock = threading.RLock()
_callbacks: dict[str, dict[str, Any]] = {}


class OverlayAction:
    """Direct Kotlin-side tap actions (zero Python round-trip)."""

    @staticmethod
    def dismiss() -> dict[str, Any]:
        return {"action": "dismiss"}

    @staticmethod
    def commit_media(
        mem_id: str,
        mime_type: str = "image/gif",
        description: str | None = None,
        *,
        dismiss: bool = True,
    ) -> dict[str, Any]:
        spec: dict[str, Any] = {
            "action": "commit_media",
            "mem_id": str(mem_id),
            "mime_type": str(mime_type),
            "dismiss": bool(dismiss),
        }
        if description is not None:
            spec["description"] = str(description)
        return spec

    @staticmethod
    def copy_text(text: str, *, dismiss: bool = False) -> dict[str, Any]:
        return {"action": "copy_text", "text": str(text), "dismiss": bool(dismiss)}

    @staticmethod
    def insert_text(text: str, *, dismiss: bool = True) -> dict[str, Any]:
        return {"action": "insert_text", "text": str(text), "dismiss": bool(dismiss)}

    @staticmethod
    def toast(text: str) -> dict[str, Any]:
        return {"action": "toast", "text": str(text)}


class OverlayHandle(_state.LeasedHandle):
    """Async handle for an active plugin overlay (`async with`, `update`, `wait`, `dismiss`)."""

    def __init__(
        self,
        overlay_id: str,
        wait_event: asyncio.Event | None = None,
        last_event_box: list[dict[str, Any] | None] | None = None,
        *,
        leased: bool = True,
    ) -> None:
        super().__init__(lease_kind="overlay", lease_key=overlay_id, leased=leased)
        self.id = str(overlay_id)
        self._wait_event = wait_event
        self._last_event_box = last_event_box if last_event_box is not None else [None]
        if leased:
            with _lock:
                entry = _callbacks.get(self.id)
                if entry is not None:
                    entry["stop_heartbeat"] = self._stop_heartbeat
            self._ensure_heartbeat()

    async def update(self, spec: dict[str, Any] | None = None, **kwargs: Any) -> OverlayHandle:
        return await draw(spec, id=self.id, **kwargs)

    async def wait(self, timeout: float | None = None) -> dict[str, Any] | None:
        """Suspend until a tap callback or dismiss fires (0% CPU, instant Pause wakeup)."""
        with _lock:
            entry = _callbacks.get(self.id)
            ev = entry.get("wait_event") if entry is not None else self._wait_event
            box = entry.get("last_event_box") if entry is not None else self._last_event_box
        if ev is None:
            return dict(box[0]) if box[0] is not None else None
        if not ev.is_set():
            pause_ev = _state._get_pause_event()
            wait_task = asyncio.create_task(ev.wait())
            pause_task = asyncio.create_task(pause_ev.wait())
            try:
                done, pending = await asyncio.wait(
                    {wait_task, pause_task},
                    timeout=timeout,
                    return_when=asyncio.FIRST_COMPLETED,
                )
                for task in pending:
                    task.cancel()
                if pause_ev.is_set():
                    raise ServicePaused("paused")
                if not done:
                    return None
            finally:
                for task in (wait_task, pause_task):
                    if not task.done():
                        task.cancel()
        with _lock:
            result = dict(box[0]) if box[0] is not None else None
            box[0] = None
            ev.clear()
        return result

    async def dismiss(self) -> bool:
        if self._closed:
            return False
        self._closed = True
        self._stop_heartbeat()
        return await self._dismiss_remote()

    async def _dismiss_remote(self) -> bool:
        clear_callbacks(self.id)
        return bool(await _state.invoke("overlayDismiss", self.id, action="overlay.dismiss"))

    async def _on_close(self) -> None:
        await self._dismiss_remote()

    def __str__(self) -> str:
        return self.id


def clear_callbacks(overlay_id: str | None = None) -> None:
    with _lock:
        if overlay_id is None:
            _callbacks.clear()
        else:
            _callbacks.pop(str(overlay_id), None)


def clear_owner_callbacks(owner_id: str) -> None:
    with _lock:
        stale = [oid for oid, entry in _callbacks.items() if entry.get("owner_id") == owner_id]
        for oid in stale:
            _callbacks.pop(oid, None)


def clear_module_callbacks(module_id: str) -> None:
    with _lock:
        stale = [oid for oid, entry in _callbacks.items() if entry.get("module_id") == module_id]
        for oid in stale:
            _callbacks.pop(oid, None)


def _extract_callbacks(node: Any, action_map: dict[str, Callable[..., Any]], counter: list[int]) -> Any:
    if isinstance(node, list):
        return [_extract_callbacks(item, action_map, counter) for item in node]
    if not isinstance(node, dict):
        return node
    out: dict[str, Any] = {}
    for key, val in node.items():
        if key == "on_tap" and callable(val):
            raw_id = node.get("id")
            aid = str(raw_id) if isinstance(raw_id, str) and raw_id.strip() else f"cb_{counter[0]}"
            counter[0] += 1
            action_map[aid] = val
            out[key] = {"action": "py", "id": aid}
        elif key in ("root", "children", "buttons", "items") or isinstance(val, (dict, list)):
            out[key] = _extract_callbacks(val, action_map, counter)
        else:
            out[key] = val
    return out


def _accepts_arg(cb: Callable[..., Any]) -> bool:
    try:
        params = list(inspect.signature(cb).parameters.values())
    except (TypeError, ValueError):
        return False
    if not params:
        return False
    return any(
        p.kind in (inspect.Parameter.POSITIONAL_ONLY, inspect.Parameter.POSITIONAL_OR_KEYWORD, inspect.Parameter.VAR_POSITIONAL)
        for p in params
    )


async def can_draw() -> bool:
    """Return True if Display over other apps (SYSTEM_ALERT_WINDOW) is granted."""
    return bool(await _state.invoke("overlayCanDraw", action="overlay.can_draw"))


def _merge_overlay_spec(
    spec: dict[str, Any] | None,
    *,
    overlay_id: str | None,
    duration_ms: int,
    persist: bool,
    touchable: bool,
    overrides: dict[str, Any],
) -> dict[str, Any]:
    raw: dict[str, Any] = dict(spec) if isinstance(spec, dict) else {}
    raw["id"] = str(overlay_id or raw.get("id") or f"ov_{uuid.uuid4().hex[:10]}")
    for key, val in overrides.items():
        if val is not None:
            raw[key] = val
    raw.setdefault("duration_ms", int(duration_ms))
    if duration_ms != 0:
        raw["duration_ms"] = int(duration_ms)
    raw["persist"] = bool(persist) if persist else bool(raw.get("persist", False))
    raw["touchable"] = False if not touchable else bool(raw.get("touchable", True))
    return raw


async def draw(
    spec: dict[str, Any] | None = None,
    *,
    id: str | None = None,
    preset: str | None = None,
    root: dict[str, Any] | None = None,
    duration_ms: int = 0,
    persist: bool = False,
    touchable: bool = True,
    anchor: dict[str, Any] | None = None,
    style: dict[str, Any] | None = None,
    title: str | None = None,
    body: str | None = None,
    items: list[dict[str, Any]] | None = None,
    buttons: list[dict[str, Any]] | None = None,
    columns: int | None = None,
    select_mode: str | None = None,
    fallback_toast: str | None = None,
    on_dismiss: Callable[..., Any] | None = None,
) -> OverlayHandle:
    """Draw or update a custom HTML-like plugin overlay inside the active target app pane."""
    raw = _merge_overlay_spec(
        spec,
        overlay_id=id,
        duration_ms=duration_ms,
        persist=persist,
        touchable=touchable,
        overrides={
            "preset": preset,
            "root": root,
            "anchor": anchor,
            "style": style,
            "title": title,
            "body": body,
            "items": items,
            "buttons": buttons,
            "columns": int(columns) if columns is not None else None,
            "select_mode": select_mode,
            "fallback_toast": fallback_toast,
        },
    )
    overlay_id = raw["id"]

    action_map: dict[str, Callable[..., Any]] = {}
    sanitized = _extract_callbacks(raw, action_map, [0])
    scope = _state.get_scope()
    try:
        wait_ev: asyncio.Event | None = asyncio.Event()
    except RuntimeError:
        wait_ev = None

    with _lock:
        prev = _callbacks.get(overlay_id)
        box: list[dict[str, Any] | None] = (
            prev["last_event_box"] if prev and "last_event_box" in prev else [None]
        )
        _callbacks[overlay_id] = {
            "owner_id": scope.owner_id,
            "module_id": scope.module_id,
            "expected_package": scope.expected_package,
            "actions": action_map,
            "on_dismiss": on_dismiss if callable(on_dismiss) else (prev.get("on_dismiss") if prev else None),
            "wait_event": (prev.get("wait_event") if prev and prev.get("wait_event") is not None else wait_ev),
            "last_event_box": box,
        }

    try:
        ok = await _state.invoke(
            "overlayDraw",
            scope.owner_id,
            scope.module_id,
            json.dumps(sanitized, ensure_ascii=False),
            action="overlay.draw",
        )
    except Exception:
        clear_callbacks(overlay_id)
        raise

    if not ok:
        clear_callbacks(overlay_id)
        raise ActionFailed(action="overlay.draw", reason="overlay_failed")

    with _lock:
        cur = _callbacks.get(overlay_id, {})
        ev = cur.get("wait_event")
        out_box = cur.get("last_event_box")
    return OverlayHandle(overlay_id, ev, out_box, leased=not raw.get("persist", False))


async def dismiss(overlay_id: str) -> bool:
    clear_callbacks(overlay_id)
    return bool(await _state.invoke("overlayDismiss", str(overlay_id), action="overlay.dismiss"))


async def dispatch_callback(
    overlay_id: str,
    event_kind: str,
    node_id: str = "",
    selected_ids_json: str = "[]",
) -> str:
    """Invoked by Kotlin on the asyncio RPC loop for overlay tap/dismiss callbacks."""
    from . import dispatcher

    key = str(overlay_id)
    try:
        parsed_selected = json.loads(selected_ids_json) if selected_ids_json else []
        selected_ids = [str(x) for x in parsed_selected] if isinstance(parsed_selected, list) else []
    except (ValueError, TypeError):
        selected_ids = []

    event: dict[str, Any] = {
        "overlay_id": key,
        "event": str(event_kind),
        "node_id": str(node_id),
        "selected_ids": selected_ids,
    }

    with _lock:
        entry = _callbacks.get(key)
    if entry is None:
        return json.dumps({"ok": False, "code": "missing_callback"})

    ev = entry.get("wait_event")
    with _lock:
        entry["last_event_box"][0] = event
    if ev is not None:
        ev.set()

    if event_kind == "dismiss":
        cb = entry.get("on_dismiss")
        stop_hb = entry.get("stop_heartbeat")
        if callable(stop_hb):
            stop_hb()
        clear_callbacks(key)
    elif event_kind == "tap":
        cb = entry.get("actions", {}).get(str(node_id))
    else:
        return json.dumps({"ok": False, "code": "invalid_event"})

    if not callable(cb):
        return json.dumps({"ok": True, "called": False})

    raw_owner = entry.get("owner_id")
    scope = _state.CallScope(
        owner_id=str(raw_owner or f"overlay:{key}"),
        module_id=entry.get("module_id"),
        cmd=f"overlay:{event_kind}",
        expected_package=entry.get("expected_package"),
    )
    try:
        with _state.use_scope(scope, clear_refs=not raw_owner):
            if _accepts_arg(cb):
                await dispatcher._invoke_callable(cb, event)
            else:
                await dispatcher._invoke_callable(cb)
        return json.dumps({"ok": True, "called": True})
    except Exception as exc:  # noqa: BLE001 — return callback errors as JSON payload
        return _state.format_error_json(exc)
