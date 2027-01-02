from __future__ import annotations

import json
from dataclasses import dataclass
from typing import Any

from . import _state
from .errors import ActionFailed

MAX_BUTTONS = 3
_UNSET: Any = object()


@dataclass(frozen=True)
class DialogButton:
    label: str
    id: str | None = None
    primary: bool = False


async def show_dialog(
    title: str,
    body: str = "",
    *,
    subtitle: str | None = None,
    details: str | None = None,
    header: dict[str, Any] | None = _UNSET,
    footer: dict[str, Any] | None = _UNSET,
    via: str = "auto",
    buttons: list[DialogButton | tuple[str, str] | str] | None = None,
    timeout_ms: int = 30_000,
    cancelable: bool = True,
    editable: bool = False,
) -> str | None:
    """Show a generic overlay dialog and return the chosen button id (or JSON with edited text)."""
    btn_specs: list[dict[str, Any]] = []
    if buttons:
        for idx, raw_btn in enumerate(buttons[:MAX_BUTTONS]):
            if isinstance(raw_btn, DialogButton):
                label = str(raw_btn.label).strip()
                btn_id = str(raw_btn.id or f"btn_{idx}").strip()
                primary = bool(raw_btn.primary)
            elif isinstance(raw_btn, tuple) and len(raw_btn) == 2:
                label = str(raw_btn[0]).strip()
                btn_id = str(raw_btn[1]).strip()
                primary = False
            elif isinstance(raw_btn, str):
                label = raw_btn.strip()
                btn_id = label.lower().replace(" ", "_") or f"btn_{idx}"
                primary = False
            else:
                raise ActionFailed(action="show_dialog", reason="invalid_button")
            if not label or not btn_id:
                raise ActionFailed(action="show_dialog", reason="invalid_button")
            btn_specs.append({"id": btn_id, "label": label, "primary": primary})
    else:
        btn_specs = [{"id": "ok", "label": "OK", "primary": True}]

    spec: dict[str, Any] = {
        "title": str(title),
        "subtitle": str(subtitle) if subtitle is not None else None,
        "body": str(body),
        "details": str(details) if details is not None else None,
        "buttons": btn_specs,
        "timeout_ms": int(timeout_ms),
        "cancelable": bool(cancelable),
        "editable": bool(editable),
    }
    if header is not _UNSET:
        spec["header"] = dict(header) if isinstance(header, dict) else None
    if footer is not _UNSET:
        spec["footer"] = dict(footer) if isinstance(footer, dict) else None
    norm_via = str(via or "auto").strip().lower()
    if norm_via in ("ime", "overlay"):
        spec["via"] = norm_via
    scope = _state.get_scope()
    choice = await _state.invoke(
        "showDialog",
        scope.module_id,
        json.dumps(spec, ensure_ascii=False),
        action="show_dialog",
        check_paused=True,
    )
    return choice or None


def parse_confirm_choice(raw: str | None, fallback_text: str) -> str:
    """Normalize an editable confirm dialog result to JSON `{"choice": ..., "text": ...}`."""
    choice = "reject"
    text = fallback_text
    if isinstance(raw, str) and raw:
        stripped = raw.strip()
        if stripped.startswith("{"):
            try:
                parsed = json.loads(stripped)
                if isinstance(parsed, dict):
                    choice = str(parsed.get("choice") or "reject")
                    if "text" in parsed and parsed["text"] is not None:
                        text = str(parsed["text"])
            except (json.JSONDecodeError, TypeError):
                choice = "reject"
        else:
            choice = stripped
    if choice not in ("allow", "insert", "reject"):
        choice = "reject"
    return json.dumps({"choice": choice, "text": text}, ensure_ascii=False)


def format_reply_details(reply: dict[str, Any] | str | None) -> str | None:
    """Format a quoted reply dict or JSON string into the standard dialog detail line."""
    if isinstance(reply, str) and reply:
        try:
            rep = json.loads(reply)
        except (json.JSONDecodeError, TypeError):
            return None
    else:
        rep = reply if isinstance(reply, dict) else None
    if not isinstance(rep, dict):
        return None
    snippet = str(rep.get("snippet") or rep.get("text") or "").strip()
    if not snippet:
        return None
    sender = str(rep.get("sender") or rep.get("from_user") or "").strip()
    return f"Replying to {sender}: {snippet[:120]}" if sender else f"Replying to: {snippet[:120]}"


async def default_confirm_send(
    trigger: str,
    text: str,
    chat_label: str,
    reply_json: dict[str, Any] | str | None = None,
    *,
    default_subtitle: str | None = None,
    timeout_ms: int = 30_000,
) -> str:
    """Shared send confirmation prompt used by default and app adapters."""
    raw = await show_dialog(
        title=trigger,
        subtitle=chat_label or default_subtitle,
        body=text,
        details=format_reply_details(reply_json),
        via="ime",
        editable=False,
        timeout_ms=timeout_ms,
        buttons=[
            DialogButton("Reject", id="reject"),
            DialogButton("Insert", id="insert"),
            DialogButton("Send", id="allow", primary=True),
        ],
    )
    return parse_confirm_choice(raw, text)
