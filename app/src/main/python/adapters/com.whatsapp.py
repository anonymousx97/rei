"""Bundled app adapter for WhatsApp (com.whatsapp).

Seeded into `filesDir/python/adapters/com.whatsapp.py` on first use and editable via SAF.
Delete or tap Reset in Modules UI to restore this default.

Security notes enforced by Kotlin HostBridge & sdk.loader:
- extract_context() and before_send() run read-only.
- before_insert() may only scroll (SCROLL_BACKWARD / SCROLL_FORWARD) and perform host-gated swipes.
- click_send() performs WhatsApp's Mic -> Send wait loop and triggers HostBridge.ctxCommitSend(),
  which re-verifies Pause, Allowlist, opt-in SEND, STRONG chat match, !isPassword, and unchanged input.
- reply_to() / Message.reply() always routes through HostBridge.ctxSend (opt-in SEND required).
"""

from __future__ import annotations

import json
import re
import time
from collections.abc import AsyncIterator, Iterator
from dataclasses import dataclass
from typing import Any

import sdk
from sdk import _state
from sdk.errors import ActionFailed, SdkError, ServicePaused

PKG = "com.whatsapp"
ID_HEADER_CONTAINER = "com.whatsapp:id/conversation_contact"
ID_HEADER_NAME = "com.whatsapp:id/conversation_contact_name"
ID_HEADER_STATUS = "com.whatsapp:id/conversation_contact_status"
ID_CONTACT_PHOTO = "com.whatsapp:id/conversation_contact_photo"
ID_CONTACT_PHOTO_VIEW = "com.whatsapp:id/contact_photo_view"
ID_COORDINATOR = "com.whatsapp:id/coordinator"
ID_LIST = "android:id/list"
ID_ROW_PREFIX = "com.whatsapp:id/conversation_row_"
ID_NAME_IN_GROUP = "com.whatsapp:id/name_in_group_tv"
ID_MESSAGE_TEXT = "com.whatsapp:id/message_text"
ID_STICKER_IMAGE = "com.whatsapp:id/sticker_image"
ID_DATE = "com.whatsapp:id/date"
ID_STATUS = "com.whatsapp:id/status"
ID_QUOTED_BUBBLE = "com.whatsapp:id/bubble_quoted_message_frame"
ID_QUOTED_CANCEL = "com.whatsapp:id/quoted_preview_cancel"
ID_QUOTED_TITLE = "com.whatsapp:id/quoted_title"
ID_QUOTED_TEXT = "com.whatsapp:id/quoted_text"
ID_INPUT_ENTRY = "com.whatsapp:id/entry"
ID_SEND = "com.whatsapp:id/send"

TAIL_COUNT = 3
MAX_TITLE_CHARS = 120
MAX_SNIPPET_CHARS = 240
MAX_SCROLL_STEPS = 8
MAX_SCROLL_BUDGET_MS = 3000
SCROLL_SETTLE_MS = 300
SCROLL_SETTLE_RETRIES = 3
VERIFY_DELAY_MS = 350
SWIPE_DURATION_MS = 220
MAX_GESTURE_COORD = 16384
SEND_INITIAL_DELAY_MS = 250
SEND_POLL_MS = 200
SEND_UNCHANGED_SETTLE_MS = 300
SEND_WAIT_MS = 800

_SPACE_RE = re.compile(r"\s+")


@dataclass
class _Row:
    ref: int | None
    bounds: sdk.Bounds
    sender: str | None
    body: str | None
    time: str | None
    has_status: bool
    kind: str | None
    quoted_sender: str | None
    quoted_body: str | None
    sig: str


@dataclass
class _ChatState:
    chat: sdk.Chat
    tail_items: list[str]
    input_view_id: str
    reply_meta: dict[str, str | None] | None
    list_node: sdk.Node | None
    rows: list[_Row]


def _norm(raw: str | None) -> str | None:
    if not isinstance(raw, str):
        return None
    cleaned = raw.replace("\u202f", " ").replace("\u00a0", " ")
    cleaned = _SPACE_RE.sub(" ", cleaned).strip()
    return cleaned or None


def _take(raw: str | None, max_chars: int) -> str | None:
    text = _norm(raw)
    if text is None:
        return None
    return text[:max_chars]


def _as_dict(raw: dict[str, Any] | str | None) -> dict[str, Any] | None:
    if isinstance(raw, dict):
        return raw
    if isinstance(raw, str) and raw:
        try:
            parsed = json.loads(raw)
        except (json.JSONDecodeError, TypeError):
            return None
        return parsed if isinstance(parsed, dict) else None
    return None


def _walk_ancestors(node: sdk.Node, by_ref: dict[int, sdk.Node], max_steps: int = 64) -> Iterator[int]:
    cur = node.parent
    for _ in range(max_steps):
        if cur is None:
            return
        yield cur
        parent = by_ref.get(cur)
        cur = parent.parent if parent is not None else None


def _is_descendant(node: sdk.Node, ancestor_ref: int | None, by_ref: dict[int, sdk.Node]) -> bool:
    return ancestor_ref is not None and any(ref == ancestor_ref for ref in _walk_ancestors(node, by_ref))


def _find_owning_row(
    node: sdk.Node,
    by_ref: dict[int, sdk.Node],
    row_ref_to_idx: dict[int, int],
) -> int | None:
    return next((row_ref_to_idx[ref] for ref in _walk_ancestors(node, by_ref) if ref in row_ref_to_idx), None)


def _build_row(row: sdk.Node, descendants: list[sdk.Node], by_ref: dict[int, sdk.Node]) -> _Row:
    bubble_refs = [d.ref for d in descendants if d.id == ID_QUOTED_BUBBLE and d.ref is not None]
    main_nodes: list[sdk.Node] = []
    bubble_nodes: list[sdk.Node] = []
    for d in descendants:
        target = bubble_nodes if any(_is_descendant(d, b_ref, by_ref) for b_ref in bubble_refs) else main_nodes
        target.append(d)

    def _first(nodes: list[sdk.Node], view_id: str, attr: str = "text", fallback: str | None = None) -> str | None:
        hit = next((n for n in nodes if n.id == view_id), None)
        if hit is None:
            return None
        val = getattr(hit, attr)
        return _norm(val if (val is not None or fallback is None) else getattr(hit, fallback))

    sender = _first(main_nodes, ID_NAME_IN_GROUP)
    primary_body = _first(main_nodes, ID_MESSAGE_TEXT) or _first(main_nodes, ID_STICKER_IMAGE, attr="desc")
    date_txt = _first(main_nodes, ID_DATE)
    has_status = any(n.id == ID_STATUS for n in main_nodes)
    quoted_sender = _first(bubble_nodes, ID_QUOTED_TITLE, fallback="desc")
    quoted_body = _first(bubble_nodes, ID_QUOTED_TEXT, fallback="desc")
    row_kind = row.id[len(ID_ROW_PREFIX) :] if (row.id and row.id.startswith(ID_ROW_PREFIX)) else ""
    sig = "\x1f".join(
        [
            row_kind,
            sender or "",
            primary_body or "",
            quoted_sender or "",
            quoted_body or "",
            date_txt or "",
        ]
    )
    return _Row(
        ref=row.ref,
        bounds=row.bounds,
        sender=sender,
        body=primary_body,
        time=date_txt,
        has_status=has_status,
        kind=row_kind or None,
        quoted_sender=quoted_sender,
        quoted_body=quoted_body,
        sig=sig,
    )


def _parse_rows(
    nodes: list[sdk.Node],
    row_nodes: list[sdk.Node],
    by_ref: dict[int, sdk.Node],
) -> list[_Row]:
    if not row_nodes:
        return []
    row_ref_to_idx = {r.ref: i for i, r in enumerate(row_nodes) if r.ref is not None}
    children_by_row: list[list[sdk.Node]] = [[] for _ in row_nodes]

    for node in nodes:
        if node.id and node.id.startswith(ID_ROW_PREFIX):
            continue
        owner = _find_owning_row(node, by_ref, row_ref_to_idx)
        if owner is not None:
            children_by_row[owner].append(node)

    return [_build_row(row, descendants, by_ref) for row, descendants in zip(row_nodes, children_by_row, strict=True)]


def _resolve_senders(rows: list[_Row], is_group: bool, header_title: str | None) -> list[str | None]:
    """Resolve incoming senders forward (oldest -> newest) for consecutive group bubbles."""
    resolved: list[str | None] = []
    last_incoming: str | None = None
    for row in rows:
        if row.has_status:
            last_incoming = None
            resolved.append("me")
        elif not is_group:
            resolved.append(row.sender or header_title)
        elif row.sender is not None:
            last_incoming = row.sender
            resolved.append(row.sender)
        elif row.time is None:
            last_incoming = None
            resolved.append(None)
        else:
            resolved.append(last_incoming)
    return resolved


def _classify_row_match(
    row: _Row,
    row_sender: str | None,
    sender: str | None,
    is_group: bool,
    norm_header: str | None,
) -> str | None:
    if is_group:
        if row.has_status:
            return "other"
        return "incoming" if (sender is not None and row_sender == sender) else None
    if norm_header is not None and sender is not None:
        return "other" if ((sender == norm_header and not row.has_status) or row.has_status) else None
    return "other"


def _find_unique_row(
    rows: list[_Row],
    reply_sender: str | None,
    reply_snippet: str | None,
    reply_time: str | None,
    is_group: bool,
    header_title: str | None,
) -> tuple[str, _Row | None]:
    snippet = _norm(reply_snippet)
    if not snippet:
        return "not_found", None
    sender = _norm(reply_sender)
    target_time = _norm(reply_time)
    norm_header = _norm(header_title) if (not is_group and header_title) else None

    resolved_senders = _resolve_senders(rows, is_group, header_title)
    matched_incoming: list[_Row] = []
    matched_other: list[_Row] = []

    for row, row_sender in zip(rows, resolved_senders, strict=True):
        if row.body != snippet or (target_time is not None and row.time != target_time):
            continue
        bucket = _classify_row_match(row, row_sender, sender, is_group, norm_header)
        if bucket == "incoming":
            matched_incoming.append(row)
        elif bucket == "other":
            matched_other.append(row)

    candidates = matched_incoming if (is_group and matched_incoming) else matched_other
    if not candidates:
        return "not_found", None
    return ("unique", candidates[0]) if len(candidates) == 1 else ("ambiguous", None)


def _matches_preview(exp_sender: str | None, exp_snippet: str | None, actual: dict[str, Any] | None) -> bool:
    if not actual:
        return False
    es, as_ = _norm(exp_snippet), _norm(actual.get("snippet"))
    eo, ao = _norm(exp_sender), _norm(actual.get("sender"))
    if es is None and eo is None:
        return False
    if es != as_:
        return False
    return eo is None or eo == ao


def _find_state_anchors(
    nodes: list[sdk.Node],
) -> tuple[int | None, sdk.Node | None, int | None, sdk.Node | None]:
    header_ref: int | None = None
    list_node: sdk.Node | None = None
    coord_ref: int | None = None
    pfp_node: sdk.Node | None = None
    pfp_fallback: sdk.Node | None = None
    for n in nodes:
        if n.id == ID_HEADER_CONTAINER and header_ref is None:
            header_ref = n.ref
        elif n.id == ID_LIST and list_node is None:
            list_node = n
        elif n.id == ID_COORDINATOR and coord_ref is None:
            coord_ref = n.ref
        elif n.id == ID_CONTACT_PHOTO and pfp_node is None:
            pfp_node = n
        elif n.id == ID_CONTACT_PHOTO_VIEW and pfp_fallback is None:
            pfp_fallback = n
    return header_ref, list_node, coord_ref, pfp_node or pfp_fallback


def _extract_header_info(
    nodes: list[sdk.Node],
    header_ref: int | None,
    by_ref: dict[int, sdk.Node],
) -> tuple[str | None, str | None]:
    header_title: str | None = None
    subtitle: str | None = None
    for n in nodes:
        if header_ref is not None and not _is_descendant(n, header_ref, by_ref):
            continue
        if n.id == ID_HEADER_NAME and header_title is None:
            header_title = _take(n.text, MAX_TITLE_CHARS)
        elif n.id == ID_HEADER_STATUS and subtitle is None:
            subtitle = _take(n.text, MAX_TITLE_CHARS)
    return header_title, subtitle


def _collect_row_nodes(
    nodes: list[sdk.Node],
    list_node: sdk.Node | None,
    by_ref: dict[int, sdk.Node],
) -> list[sdk.Node]:
    if list_node is None:
        return []
    list_ref = list_node.ref
    out: list[sdk.Node] = []
    for n in nodes:
        if not (n.id and n.id.startswith(ID_ROW_PREFIX)):
            continue
        if list_ref is not None and n.parent is not None:
            is_member = n.parent == list_ref
        elif list_ref is not None:
            is_member = _is_descendant(n, list_ref, by_ref)
        else:
            is_member = n.depth == list_node.depth + 1
        if is_member:
            out.append(n)
    return out


def _extract_reply_meta(
    nodes: list[sdk.Node],
    rows: list[_Row],
    list_ref: int | None,
    coord_ref: int | None,
    by_ref: dict[int, sdk.Node],
    is_group: bool,
    header_title: str | None,
) -> dict[str, str | None] | None:
    bubble_refs = [n.ref for n in nodes if n.id == ID_QUOTED_BUBBLE and n.ref is not None]

    def outside_list_and_bubbles(node: sdk.Node) -> bool:
        if list_ref is not None and _is_descendant(node, list_ref, by_ref):
            return False
        return not any(_is_descendant(node, b_ref, by_ref) for b_ref in bubble_refs)

    cancel_node = next((n for n in nodes if n.id == ID_QUOTED_CANCEL and outside_list_and_bubbles(n)), None)
    if cancel_node is None:
        return None
    preview_parent = cancel_node.parent if cancel_node.parent is not None else coord_ref
    r_sender: str | None = None
    r_snippet: str | None = None
    for n in nodes:
        if not outside_list_and_bubbles(n):
            continue
        if preview_parent is not None and n.parent is not None and n.parent != preview_parent:
            continue
        if n.id == ID_QUOTED_TITLE and r_sender is None:
            r_sender = _take(n.text or n.desc, MAX_TITLE_CHARS)
        elif n.id == ID_QUOTED_TEXT and r_snippet is None:
            r_snippet = _take(n.text or n.desc, MAX_SNIPPET_CHARS)
    if r_sender is None and r_snippet is None:
        return None
    status, hit = _find_unique_row(rows, r_sender, r_snippet, None, is_group, header_title)
    return {
        "sender": r_sender,
        "snippet": r_snippet,
        "time": hit.time if (status == "unique" and hit is not None and hit.time) else None,
    }


def _parse_state(snap: sdk.Snapshot | None) -> _ChatState | None:
    if snap is None or snap.package != PKG or not snap.nodes:
        return None

    nodes = snap.nodes
    by_ref = {n.ref: n for n in nodes if n.ref is not None}
    header_ref, list_node, coord_ref, photo = _find_state_anchors(nodes)
    header_title, subtitle = _extract_header_info(nodes, header_ref, by_ref)
    row_nodes = _collect_row_nodes(nodes, list_node, by_ref)
    rows = _parse_rows(nodes, row_nodes, by_ref)

    sub_is_list = subtitle is not None and "," in subtitle
    is_group = any(r.sender is not None for r in rows) or sub_is_list
    kind = "group" if is_group else ("dm" if (header_title is not None and list_node is not None) else None)
    list_ref = list_node.ref if list_node is not None else None
    reply_meta = _extract_reply_meta(nodes, rows, list_ref, coord_ref, by_ref, kind == "group", header_title)

    photo_bounds = photo.bounds if (photo is not None and photo.bounds.is_valid()) else None
    chat = sdk.Chat(
        package=PKG,
        key=header_title,
        kind=kind,
        subtitle=subtitle,
        subtitle_is_list=sub_is_list,
        structured=(header_title is not None or list_node is not None),
        has_pfp=photo_bounds is not None,
        photo_bounds=photo_bounds,
    )
    tail_items = [r.sig for r in rows[-TAIL_COUNT:]]

    return _ChatState(
        chat=chat,
        tail_items=tail_items,
        input_view_id=ID_INPUT_ENTRY,
        reply_meta=reply_meta,
        list_node=list_node,
        rows=rows,
    )


async def _capture_state() -> _ChatState | None:
    try:
        snap = await sdk.snapshot(raw=False, tree=False)
    except SdkError:
        return None
    return _parse_state(snap)


def _same_chat(origin_key: str | None, state: _ChatState | None) -> bool:
    return bool(state and state.chat.structured and origin_key and state.chat.key == origin_key)


def _compute_swipe(
    row_bounds: sdk.Bounds | None,
    list_bounds: sdk.Bounds | None,
) -> list[list[list[float]]] | None:
    if row_bounds is None or not row_bounds.is_valid():
        return None
    top, bottom = row_bounds.top, row_bounds.bottom
    if list_bounds is not None and list_bounds.is_valid():
        top = max(top, list_bounds.top)
        bottom = min(bottom, list_bounds.bottom)
    width = row_bounds.width
    if width < 120 or (bottom - top) < 24:
        return None
    y = (top + bottom) / 2.0
    start_x = row_bounds.left + width * 0.22
    drag = max(120.0, min(560.0, width * 0.35))
    end_x = min(start_x + drag, row_bounds.right - width * 0.08)
    if end_x - start_x < 80:
        return None
    if start_x < 0 or end_x > MAX_GESTURE_COORD or y < 0 or y > MAX_GESTURE_COORD:
        return None
    return [[[start_x, y], [end_x, y]]]


def _content_sig(snap: sdk.Snapshot) -> str:
    nodes = snap.nodes or []
    list_idx = next((i for i, n in enumerate(nodes) if n.id == ID_LIST), -1)
    relevant = nodes[list_idx + 1 :] if list_idx >= 0 else nodes
    parts: list[str] = []
    for n in relevant:
        if n.id == ID_INPUT_ENTRY:
            break
        if n.id and (n.id.startswith(ID_ROW_PREFIX) or n.text or n.desc):
            parts.append(f"{n.id}:{n.text or n.desc or ''}:{n.bounds.top}:{n.bounds.bottom}")
    return "|".join(parts)


def _find_list_node(snap: sdk.Snapshot) -> sdk.Node | None:
    return next(
        (n for n in (snap.nodes or []) if n.id == ID_LIST and n.scrollable and n.ref is not None),
        None,
    )


def _top_key(rows: list[_Row]) -> str | None:
    if not rows or not rows[0].bounds.is_valid():
        return None
    first = rows[0]
    return f"{first.sig}|{first.bounds.top}|{first.bounds.bottom}"


def _rows_to_messages(
    state: _ChatState,
    *,
    chat: sdk.Chat | None = None,
    ctx: sdk.Context | None = None,
) -> list[sdk.Message]:
    target_chat = chat or state.chat
    resolved_senders = _resolve_senders(state.rows, state.chat.kind == "group", state.chat.key)
    out: list[sdk.Message] = []
    for row, sender in zip(reversed(state.rows), reversed(resolved_senders), strict=True):
        body = row.body or ""
        quoted: sdk.Message | None = None
        if row.quoted_body or row.quoted_sender:
            q_text = row.quoted_body or ""
            quoted = sdk.Message(
                text=q_text,
                input=q_text,
                sender=row.quoted_sender,
                chat=target_chat,
                _ctx=ctx,
            )
        out.append(
            sdk.Message(
                text=body,
                input=body,
                sender=sender,
                time=row.time,
                is_me=row.has_status,
                kind=row.kind,
                chat=target_chat,
                reply_to_message=quoted,
                bounds=row.bounds if row.bounds.is_valid() else None,
                sig=row.sig,
                _ctx=ctx,
            )
        )
    return out


async def _find_send_node() -> sdk.Node | None:
    try:
        snap = await sdk.snapshot(raw=False, tree=False, max_nodes=1500)
    except SdkError:
        return None
    if snap.package != PKG or not snap.nodes:
        return None
    return next(
        (n for n in snap.nodes if n.id == ID_SEND and n.visible and n.clickable and n.enabled and not n.password),
        None,
    )


async def extract_context(snap_json: str | None = None) -> dict[str, Any] | None:
    """Host hook: extract chat fingerprint, photo bounds, and reply preview.

    Reuses `snap_json` when Kotlin already captured the screen snapshot for this command.
    """
    if snap_json:
        parsed = _as_dict(snap_json)
        state = _parse_state(sdk.screen.parse_snapshot(parsed)) if parsed is not None else None
    else:
        state = await _capture_state()
    if state is None:
        return None
    reply_json = json.dumps(state.reply_meta, ensure_ascii=False) if state.reply_meta is not None else None
    photo_bounds = state.chat.photo_bounds
    return {
        "structured": state.chat.structured,
        "key": state.chat.key,
        "kind": state.chat.kind,
        "subtitle": state.chat.subtitle,
        "subtitle_is_list": state.chat.subtitle_is_list,
        "tail_items": state.tail_items,
        "region_bounds": photo_bounds.to_dict() if photo_bounds is not None else None,
        "input_view_id": state.input_view_id,
        "reply_json": reply_json,
    }


async def confirm_send(
    trigger: str,
    text: str,
    chat_label: str,
    reply: dict[str, Any] | str | None = None,
) -> str:
    """Host hook: delegate WhatsApp confirmation prompt to shared `default_confirm_send`."""
    return await sdk.dialog.default_confirm_send(
        trigger,
        text,
        chat_label,
        reply,
        default_subtitle="WhatsApp",
        timeout_ms=60_000,
    )


async def before_send() -> dict[str, Any] | None:
    """Host hook: capture pre-write action button state (e.g. Mic vs Send) before Kotlin writes text."""
    node = await _find_send_node()
    if node is None:
        return None
    return {"view_id": node.id, "desc": node.desc, "bounds": node.bounds.to_dict()}


async def click_send(
    session_id: str,
    module_id: str,
    expected_text: str,
    pre_state: dict[str, Any] | str | None = None,
) -> str:
    """Host hook: wait for Mic -> Send transition and commit click through HostBridge.ctxCommitSend."""
    pre_hint = _as_dict(pre_state)
    start_ms = time.monotonic() * 1000.0
    unchanged_deadline = start_ms + SEND_UNCHANGED_SETTLE_MS
    wait_deadline = start_ms + SEND_WAIT_MS
    first_attempt = True
    last_reason = "no_send_button"
    scope = _state.get_scope()

    while True:
        try:
            await sdk.sleep_ms(SEND_INITIAL_DELAY_MS if first_attempt else SEND_POLL_MS)
        except ServicePaused:
            return "paused"
        first_attempt = False

        node = await _find_send_node()
        if node is None or node.ref is None:
            last_reason = "no_send_button"
        else:
            now_ms = time.monotonic() * 1000.0
            unchanged_from_empty = (
                bool(expected_text)
                and pre_hint is not None
                and pre_hint.get("desc") is not None
                and node.id == pre_hint.get("view_id")
                and node.desc == pre_hint.get("desc")
                and now_ms < unchanged_deadline
            )
            if unchanged_from_empty:
                last_reason = "send_button_unchanged"
            else:
                try:
                    await _state.invoke(
                        "ctxCommitSend",
                        scope.owner_id,
                        module_id,
                        session_id,
                        int(node.ref),
                        expected_text,
                        action="click_send",
                    )
                    return "sent"
                except SdkError as exc:
                    if exc.code in (
                        "paused",
                        "app_not_allowed",
                        "send_not_enabled",
                        "context_mismatch",
                        "input_changed",
                        "service_disconnected",
                    ):
                        return exc.reason or exc.code
                    last_reason = exc.reason or exc.code

        if (time.monotonic() * 1000.0) >= wait_deadline:
            return last_reason


async def _try_swipe_reply(
    matched_row: _Row,
    list_node: sdk.Node | None,
    ok_key: str | None,
    r_sender: str | None,
    r_snippet: str | None,
) -> str | None:
    swipe = _compute_swipe(
        matched_row.bounds,
        list_node.bounds if list_node is not None else None,
    )
    if swipe is None:
        return None
    try:
        swiped = await sdk.gesture(swipe, duration_ms=SWIPE_DURATION_MS)
    except SdkError:
        return "warn:attach_failed"
    if not swiped:
        return "warn:attach_failed"
    await sdk.sleep_ms(VERIFY_DELAY_MS)
    verify = await _capture_state()
    if not _same_chat(ok_key, verify):
        return "context_lost"
    if verify and _matches_preview(r_sender, r_snippet, verify.reply_meta):
        return "attached"
    return "warn:attach_failed"


async def _scroll_backward_and_wait(
    state: _ChatState,
    ok_key: str | None,
    prev_top: str | None,
    elapsed_ms: int,
    budget: int,
) -> tuple[str | None, _ChatState | None, int, str | None]:
    list_node = state.list_node
    if (
        list_node is None
        or not list_node.scrollable
        or list_node.ref is None
        or not list_node.has_action(sdk.ACTIONS.SCROLL_BACKWARD)
    ):
        return "warn:not_found", None, elapsed_ms, None
    try:
        scrolled = await list_node.scroll("backward")
    except SdkError:
        return "warn:not_found", None, elapsed_ms, None
    if not scrolled:
        return "warn:not_found", None, elapsed_ms, None

    new_top = None
    cur_state: _ChatState | None = state
    for _ in range(2):
        await sdk.sleep_ms(SCROLL_SETTLE_MS)
        elapsed_ms += SCROLL_SETTLE_MS
        cur_state = await _capture_state()
        if not _same_chat(ok_key, cur_state):
            return "context_lost", None, elapsed_ms, None
        new_top = _top_key(cur_state.rows)
        if (new_top is not None and new_top != prev_top) or elapsed_ms >= budget:
            break
    if new_top is None or new_top == prev_top:
        return "warn:not_found", None, elapsed_ms, None
    return None, cur_state, elapsed_ms, new_top


async def _check_insert_step(
    state: _ChatState | None,
    ok_key: str | None,
    ok_kind: str | None,
    r_sender: str | None,
    r_snippet: str | None,
    r_time: str | None,
) -> str | None:
    if not _same_chat(ok_key, state):
        return "context_lost"
    if state.reply_meta is not None:
        return "already_attached" if _matches_preview(r_sender, r_snippet, state.reply_meta) else "warn:conflict"
    if not r_snippet:
        return "warn:no_snippet"
    status, matched_row = _find_unique_row(state.rows, r_sender, r_snippet, r_time, ok_kind == "group", ok_key)
    if status == "ambiguous":
        return "warn:ambiguous"
    if status == "unique" and matched_row is not None:
        return await _try_swipe_reply(matched_row, state.list_node, ok_key, r_sender, r_snippet)
    return None


async def before_insert(
    origin_key: str,
    origin_kind: str,
    reply: dict[str, Any] | str | None,
    budget_ms: int = 2500,
) -> str:
    """Host hook: scroll to and swipe-to-reply to the target message before inserting."""
    reply_obj = _as_dict(reply)
    if reply_obj is None:
        return "attached"

    r_sender = _norm(reply_obj.get("sender"))
    r_snippet = _norm(reply_obj.get("snippet"))
    r_time = _norm(reply_obj.get("time"))
    ok_key = _norm(origin_key)
    ok_kind = _norm(origin_kind)
    budget = max(0, min(MAX_SCROLL_BUDGET_MS, int(budget_ms)))

    state = await _capture_state()
    elapsed_ms = 0
    scrolls = 0
    prev_top = _top_key(state.rows) if state is not None else None

    while True:
        outcome = await _check_insert_step(state, ok_key, ok_kind, r_sender, r_snippet, r_time)
        if outcome is not None:
            return outcome
        if state is None or scrolls >= MAX_SCROLL_STEPS or elapsed_ms >= budget:
            return "warn:not_found"
        err, next_state, elapsed_ms, new_top = await _scroll_backward_and_wait(
            state, ok_key, prev_top, elapsed_ms, budget
        )
        if err is not None or next_state is None:
            return err or "warn:not_found"
        scrolls += 1
        state = next_state
        prev_top = new_top


def _msg_matches(msg: sdk.Message, query: str | None, pattern: re.Pattern[str] | None) -> bool:
    if not query:
        return True
    return bool(pattern.search(msg.text)) if pattern is not None else query in msg.text


class WhatsAppContext(sdk.Context):
    """WhatsApp-specific Context subclass with direct single-hop reads & scrolling."""

    async def read_messages(self, snap: sdk.Snapshot | None = None) -> list[sdk.Message]:
        current = snap if snap is not None else await self.snapshot(raw=False, tree=False, include_ref=True)
        state = _parse_state(current)
        if state is None:
            return []
        return _rows_to_messages(state, chat=self.chat, ctx=self)

    async def _try_scroll_list(self, prev_snap: sdk.Snapshot, norm_dir: str) -> bool:
        list_node = _find_list_node(prev_snap)
        if list_node is not None and await list_node.scroll(norm_dir):
            return True
        # Re-snapshot once in case caller code cleared ScreenBridge's ref bucket.
        fresh = await self.snapshot(raw=False, tree=False, include_ref=True)
        fresh_list = _find_list_node(fresh)
        return fresh_list is not None and await fresh_list.scroll(norm_dir)

    async def scroll(self, steps: int = 3, direction: str = "backward") -> AsyncIterator[sdk.Snapshot]:
        infinite = steps == -1
        max_steps = None if infinite else max(1, int(steps))
        norm_dir = "forward" if direction in ("forward", "down", "next") else "backward"
        prev_snap: sdk.Snapshot | None = None
        prev_sig = ""
        step = 0

        while max_steps is None or step < max_steps:
            if self.paused or await self.is_context_changed():
                return
            step += 1
            if prev_snap is None:
                prev_snap = await self.snapshot(raw=False, tree=False, include_ref=True)
                prev_sig = _content_sig(prev_snap)
                yield prev_snap
                continue

            if not await self._try_scroll_list(prev_snap, norm_dir):
                return
            next_snap: sdk.Snapshot | None = None
            next_sig = prev_sig
            for _ in range(SCROLL_SETTLE_RETRIES):
                await sdk.sleep_ms(SCROLL_SETTLE_MS)
                if self.paused or await self.is_context_changed():
                    return
                candidate = await self.snapshot(raw=False, tree=False, include_ref=True)
                cand_sig = _content_sig(candidate)
                if cand_sig != prev_sig:
                    next_snap = candidate
                    next_sig = cand_sig
                    break
            if next_snap is None:
                return
            prev_snap = next_snap
            prev_sig = next_sig
            yield next_snap

    async def find_messages(
        self,
        query: str | None = None,
        *,
        limit: int | None = None,
        search_limit: int = 50,
        scroll: bool = True,
        regex: bool = False,
        budget_ms: int | None = None,
    ) -> AsyncIterator[sdk.Message]:
        pattern = re.compile(query) if (regex and query) else None
        max_matches = limit if (isinstance(limit, int) and limit > 0) else None
        max_scanned = None if search_limit == -1 else max(0, int(search_limit))
        deadline = (time.monotonic() + budget_ms / 1000.0) if (budget_ms and budget_ms > 0) else None

        seen: set[str] = set()
        scanned = 0
        matched = 0

        async for snap in self._search_pages(scroll):
            if (
                (max_matches is not None and matched >= max_matches)
                or (max_scanned is not None and scanned >= max_scanned)
                or (deadline is not None and time.monotonic() >= deadline)
                or self.paused
                or await self.is_context_changed()
            ):
                return

            for msg in await self.read_messages(snap):
                if max_scanned is not None and scanned >= max_scanned:
                    return
                sig = msg.sig or f"{msg.sender or ''}\x1f{msg.text}\x1f{msg.time or ''}"
                if sig in seen:
                    continue
                seen.add(sig)
                scanned += 1
                if not _msg_matches(msg, query, pattern):
                    continue
                matched += 1
                msg.index = matched
                yield msg
                if max_matches is not None and matched >= max_matches:
                    return

    async def _search_pages(self, scroll: bool) -> AsyncIterator[sdk.Snapshot]:
        if scroll:
            async for snap in self.scroll(steps=-1, direction="backward"):
                yield snap
        else:
            yield await self.snapshot(raw=False, tree=False, include_ref=True)

    async def reply_to(
        self,
        message: sdk.Message,
        text: str,
        clear_input: bool = False,
        mark_done: bool = False,
        confirm: bool = True,
    ) -> Any:
        if not message.text:
            raise ActionFailed(action="reply", cmd=self.cmd, chat=self.chat, reason="invalid_reply")
        # Delegates through HostBridge.ctxSend so Pause, Allowlist, STRONG chat match,
        # optional confirmation dialog, and before_insert() swipe-to-reply are enforced in Kotlin.
        return await self.send(text, clear_input=clear_input, mark_done=mark_done, reply=message, confirm=confirm)


CONTEXT_CLASS = WhatsAppContext
