from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import Any

import pytest

REPO_ROOT = Path(__file__).resolve().parents[2]
PYTHON_SRC = REPO_ROOT / "app" / "src" / "main" / "python"
if str(PYTHON_SRC) not in sys.path:
    sys.path.insert(0, str(PYTHON_SRC))

import sdk  # noqa: E402
from sdk import dispatcher, notifications  # noqa: E402


class FakeHostBridge:
    def __init__(self) -> None:
        self.paused = False
        self.context_changed = False
        self.same_chat = "STRONG"
        self.snapshot_data: dict[str, Any] = {
            "package": "com.whatsapp",
            "truncated": False,
            "count": 0,
            "nodes": [],
        }
        self.cleared_owners: list[str] = []
        self.calls: list[tuple[str, tuple[Any, ...]]] = []
        self.next_responses: dict[str, str] = {}
        self._next_notif_id = 50_000

    def _ok(self, data: Any = True) -> str:
        return json.dumps({"ok": True, "data": data})

    def _err(self, code: str, reason: str = "") -> str:
        return json.dumps({"ok": False, "code": code, "reason": reason or code})

    def _pop_or(self, method: str, default: str) -> str:
        return self.next_responses.pop(method, default)

    @property
    def paused_cache(self) -> bool:
        return self.paused

    async def is_paused(self) -> bool:
        return self.paused

    async def is_context_changed(self, session_id: str) -> bool:
        return self.context_changed

    def call_nowait(self, method: str, *args: Any) -> None:
        getattr(self, method)(*args)

    async def call(self, method: str, *args: Any, timeout_s: float = 120.0) -> Any:
        return getattr(self, method)(*args)

    def isPaused(self) -> bool:
        return self.paused

    def isContextChanged(self, session_id: str) -> bool:
        return self.context_changed

    def clearRefs(self, owner_id: str) -> None:
        self.cleared_owners.append(owner_id)

    def snapshot(
        self,
        owner_id: str,
        module_id: Any,
        expected_pkg: Any,
        raw: bool,
        tree: bool,
        max_nodes: int,
        max_depth: int,
        include_ref: bool,
    ) -> str:
        self.calls.append(("snapshot", (owner_id, module_id, expected_pkg, include_ref)))
        return self._pop_or("snapshot", self._ok(self.snapshot_data))

    def nodeAction(
        self,
        owner_id: str,
        module_id: Any,
        ref: int,
        action_id: int,
        args_json: Any,
        adapter_mode: bool,
    ) -> str:
        self.calls.append(("nodeAction", (ref, action_id, adapter_mode)))
        return self._pop_or("nodeAction", self._ok(True))

    def globalAction(self, module_id: Any, action_id: int) -> str:
        self.calls.append(("globalAction", (action_id,)))
        return self._pop_or("globalAction", self._ok(True))

    def gesture(self, module_id: Any, strokes_json: str, duration_ms: int) -> str:
        self.calls.append(("gesture", (duration_ms,)))
        return self._pop_or("gesture", self._ok(True))

    def screenshot(self, module_id: Any, bounds_json: Any, quality: int) -> str:
        self.calls.append(("screenshot", (bounds_json, quality)))
        return self._pop_or("screenshot", self._ok({"mem_id": "mem-shot-1", "width": 100, "height": 100, "size": 12}))

    def dumpScreen(self, module_id: Any, owner_id: Any) -> str:
        return self._pop_or("dumpScreen", self._ok(0))

    def memInfo(self, mem_id: str) -> str:
        return self._pop_or("memInfo", self._ok({"id": mem_id, "size": 10}))

    def memList(self) -> str:
        return self._pop_or("memList", self._ok([]))

    def memDelete(self, mem_id: str) -> str:
        return self._pop_or("memDelete", self._ok(True))

    def memShareUri(self, module_id: Any, mem_id: str, target_pkg: Any) -> str:
        return self._pop_or("memShareUri", self._ok(f"content://mem/{mem_id}"))

    def memRenderCard(self, module_id: Any, spec_json: str) -> str:
        self.calls.append(("memRenderCard", (module_id, spec_json)))
        return self._pop_or("memRenderCard", self._ok({"mem_id": "card-1", "size": 100}))

    def nowPlaying(self, module_id: Any, include_art: bool) -> str:
        self.calls.append(("nowPlaying", (module_id, include_art)))
        return self._pop_or("nowPlaying", self._ok(None))

    def imeCommitMedia(
        self,
        module_id: Any,
        mem_id: str,
        mime_type: str,
        target_pkg: Any,
        description: str,
    ) -> str:
        self.calls.append(("imeCommitMedia", (module_id, mem_id, mime_type, target_pkg, description)))
        return self._pop_or("imeCommitMedia", self._ok({"committed": True, "accepted_mimes": []}))

    def clipboardSet(self, module_id: Any, session_id: Any, text: str) -> str:
        self.calls.append(("clipboardSet", (text,)))
        return self._pop_or("clipboardSet", self._ok(True))

    def clipboardLast(self) -> str:
        return self._pop_or("clipboardLast", self._ok("clip-text"))

    def jobsSummary(self) -> str:
        return self._pop_or("jobsSummary", self._ok("No active jobs"))

    def toast(self, message: str) -> None:
        self.calls.append(("toast", (message,)))

    def logRecord(self, tag: str, level: str, message: str, verbose: bool, trace: Any) -> None:
        self.calls.append(("logRecord", (tag, level, message, verbose, trace)))

    def storageList(self, path: str) -> str:
        return self._pop_or("storageList", self._ok([]))

    def storageResolve(self, path: str) -> str:
        return self._pop_or("storageResolve", self._ok(f"/sdcard/{path}"))

    def storageReadMem(self, module_id: Any, path: str) -> str:
        return self._pop_or("storageReadMem", self._ok("mem-file-1"))

    def storageWriteMedia(self, path: str, mem_id: str) -> str:
        return self._pop_or("storageWriteMedia", self._ok(True))

    def ctxIsSameChat(self, module_id: Any, session_id: str) -> str:
        return self._pop_or("ctxIsSameChat", self._ok(self.same_chat))

    def ctxInsert(self, module_id: Any, session_id: str, text: str, clear_input: bool, mark_done: bool) -> str:
        self.calls.append(("ctxInsert", (session_id, text, clear_input, mark_done)))
        return self._pop_or("ctxInsert", self._ok(True))

    def ctxSend(
        self,
        module_id: Any,
        session_id: str,
        text: str,
        clear_input: bool,
        mark_done: bool,
        reply_json: Any,
        confirm: bool = True,
    ) -> str:
        self.calls.append(("ctxSend", (session_id, text, clear_input, mark_done, reply_json, confirm)))
        return self._pop_or("ctxSend", self._ok(True))

    def ctxNotify(
        self, module_id: Any, session_id: str, text: str, clear_input: bool, mark_done: bool, edit_id: Any
    ) -> str:
        self.calls.append(("ctxNotify", (session_id, text, clear_input, mark_done, edit_id)))
        return self._pop_or("ctxNotify", self._ok("notif-1"))

    def ctxClearInput(self, module_id: Any, session_id: str) -> str:
        self.calls.append(("ctxClearInput", (session_id,)))
        return self._pop_or("ctxClearInput", self._ok(True))

    def ctxSetText(self, module_id: Any, session_id: str, text: str, undo_text: Any) -> str:
        self.calls.append(("ctxSetText", (session_id, text, undo_text)))
        return self._pop_or("ctxSetText", self._ok(True))

    def ctxPaste(self, module_id: Any, session_id: str, keep_prefix: str, undo_text: Any) -> str:
        self.calls.append(("ctxPaste", (session_id, keep_prefix, undo_text)))
        return self._pop_or("ctxPaste", self._ok(True))

    def ctxUndo(self, module_id: Any, session_id: str, current_text: str) -> str:
        self.calls.append(("ctxUndo", (session_id, current_text)))
        return self._pop_or("ctxUndo", self._ok(True))

    def ctxFg(self, module_id: Any, session_id: str, preceding_text: str) -> str:
        self.calls.append(("ctxFg", (session_id, preceding_text)))
        return self._pop_or("ctxFg", self._ok("done"))

    def ctxDisplay(self, session_id: str, text: str, current: float, total: float) -> str:
        self.calls.append(("ctxDisplay", (session_id, text, current, total)))
        return self._pop_or("ctxDisplay", self._ok(True))

    def ctxDisplayHide(self, session_id: str) -> str:
        self.calls.append(("ctxDisplayHide", (session_id,)))
        return self._pop_or("ctxDisplayHide", self._ok(True))

    def leasePing(self, kind: str, key: str) -> None:
        self.calls.append(("leasePing", (kind, key)))

    def ctxCommitSend(
        self,
        owner_id: str,
        module_id: Any,
        session_id: str,
        send_ref: int,
        expected_text: str,
    ) -> str:
        self.calls.append(("ctxCommitSend", (owner_id, module_id, session_id, send_ref, expected_text)))
        return self._pop_or("ctxCommitSend", self._ok(True))

    def showNotification(self, module_id: Any, spec_json: str) -> str:
        spec = json.loads(spec_json)
        self.calls.append(("showNotification", (module_id, spec)))
        req_id = spec.get("id")
        if isinstance(req_id, int) and not isinstance(req_id, bool) and req_id > 0:
            nid = req_id
        else:
            nid = self._next_notif_id
            self._next_notif_id += 1
        return self._pop_or("showNotification", self._ok(nid))

    def cancelNotification(self, notif_id: int) -> str:
        self.calls.append(("cancelNotification", (notif_id,)))
        return self._pop_or("cancelNotification", self._ok(True))

    def showDialog(self, module_id: Any, spec_json: str) -> str:
        self.calls.append(("showDialog", (module_id, json.loads(spec_json))))
        return self._pop_or("showDialog", self._ok("allow"))

    def jobSchedule(self, module_id: Any, spec_json: str) -> str:
        self.calls.append(("jobSchedule", (module_id, json.loads(spec_json))))
        return self._pop_or("jobSchedule", self._ok("job-1"))

    def jobRunNow(self, module_id: Any, task_id: str, args_json: str, kwargs_json: str) -> str:
        self.calls.append(("jobRunNow", (module_id, task_id, json.loads(args_json), json.loads(kwargs_json))))
        return self._pop_or("jobRunNow", self._ok(True))

    def jobList(self) -> str:
        return self._pop_or("jobList", self._ok([]))

    def jobCancel(self, job_id: str) -> str:
        self.calls.append(("jobCancel", (job_id,)))
        return self._pop_or("jobCancel", self._ok(True))

    def jobSetPaused(self, job_id: str, paused: bool) -> str:
        self.calls.append(("jobSetPaused", (job_id, paused)))
        return self._pop_or("jobSetPaused", self._ok(True))

    def deviceControl(self, module_id: Any, action: str, arg_json: Any) -> str:
        self.calls.append(("deviceControl", (module_id, action, arg_json)))
        return self._pop_or("deviceControl", self._ok(True))

    def envGet(self, module_id: Any, key: str) -> str:
        self.calls.append(("envGet", (module_id, key)))
        return self._pop_or("envGet", self._ok(None))

    def envKeys(self, module_id: Any) -> str:
        self.calls.append(("envKeys", (module_id,)))
        return self._pop_or("envKeys", self._ok([]))


@pytest.fixture()
def fake_bridge(tmp_path: Path) -> FakeHostBridge:
    for sub in ("sdk", "builtins", "plugins", "adapters", "tasks", "packages"):
        (tmp_path / sub).mkdir(parents=True, exist_ok=True)
    bridge = FakeHostBridge()
    sdk.init(bridge, str(tmp_path))
    dispatcher.clear_all()
    notifications.clear_callbacks()
    yield bridge
    dispatcher.clear_all()
    notifications.clear_callbacks()
