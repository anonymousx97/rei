from __future__ import annotations

import asyncio
import json

import sdk
from sdk import _state, overlay


class _FakeOverlayBridge:
    def __init__(self) -> None:
        self.calls: list[tuple[str, tuple[object, ...]]] = []

    def isPaused(self) -> bool:  # noqa: N802
        return False

    def overlayCanDraw(self) -> str:  # noqa: N802
        return json.dumps({"ok": True, "data": True})

    def overlayDraw(self, owner_id: str, module_id: str | None, spec_json: str) -> str:  # noqa: N802
        self.calls.append(("overlayDraw", (owner_id, module_id, spec_json)))
        return json.dumps({"ok": True, "data": True})

    def overlayDismiss(self, overlay_id: str) -> str:  # noqa: N802
        self.calls.append(("overlayDismiss", (overlay_id,)))
        return json.dumps({"ok": True, "data": True})

    def clearRefs(self, owner_id: str) -> None:  # noqa: N802
        self.calls.append(("clearRefs", (owner_id,)))

    def leasePing(self, kind: str, key: str) -> None:  # noqa: N802
        self.calls.append(("leasePing", (kind, key)))


def test_overlay_draw_callbacks_and_native_actions() -> None:
    async def _run() -> None:
        bridge = _FakeOverlayBridge()
        _state.configure(bridge, "/tmp/rei-test")
        _state.set_loop(asyncio.get_running_loop())
        overlay.clear_callbacks()

        events: list[dict[str, object]] = []

        class _Handler:
            def on_apply(self, ev: dict[str, object]) -> None:
                events.append(ev)

        handler = _Handler()
        scope = _state.CallScope(owner_id="sess_1", module_id="mod_gif", cmd="gif", expected_package="com.whatsapp")
        with _state.use_scope(scope):
            handle = await sdk.overlay.draw(
                id="gif_picker",
                preset="picker_row",
                title="GIFs",
                select_mode="single",
                items=[
                    {
                        "type": "image",
                        "id": "img_1",
                        "mem_id": "m1",
                        "on_tap": overlay.OverlayAction.commit_media("m1", mime_type="image/gif", dismiss=False),
                    }
                ],
                buttons=[
                    {"type": "button", "id": "apply", "text": "Apply", "on_tap": handler.on_apply},
                ],
            )
        assert handle.id == "gif_picker"
        assert bridge.calls[0][0] == "overlayDraw"
        sent = json.loads(str(bridge.calls[0][1][2]))
        assert sent["duration_ms"] == 0
        assert sent["persist"] is False
        assert sent["items"][0]["on_tap"] == {
            "action": "commit_media",
            "mem_id": "m1",
            "mime_type": "image/gif",
            "dismiss": False,
        }
        assert sent["buttons"][0]["on_tap"] == {"action": "py", "id": "apply"}

        raw = await overlay.dispatch_callback("gif_picker", "tap", "apply", json.dumps(["img_1"]))
        assert json.loads(raw)["ok"] is True
        assert events == [
            {
                "overlay_id": "gif_picker",
                "event": "tap",
                "node_id": "apply",
                "selected_ids": ["img_1"],
            }
        ]
        waited = await handle.wait(timeout=0.5)
        assert waited is not None
        assert waited["selected_ids"] == ["img_1"]

        # Dismiss wakes waiters and clears the callback map.
        dismiss_raw = await overlay.dispatch_callback("gif_picker", "dismiss", "", "[]")
        assert json.loads(dismiss_raw)["ok"] is True
        assert await handle.wait(timeout=0.5) == {
            "overlay_id": "gif_picker",
            "event": "dismiss",
            "node_id": "",
            "selected_ids": [],
        }
        assert json.loads(await overlay.dispatch_callback("gif_picker", "tap", "apply", "[]"))["ok"] is False

    asyncio.run(_run())


def test_overlay_action_helpers() -> None:
    assert overlay.OverlayAction.dismiss() == {"action": "dismiss"}
    assert overlay.OverlayAction.copy_text("hi") == {"action": "copy_text", "text": "hi", "dismiss": False}
    assert overlay.OverlayAction.insert_text("hi") == {"action": "insert_text", "text": "hi", "dismiss": True}
    assert overlay.OverlayAction.toast("ok") == {"action": "toast", "text": "ok"}


def test_leased_handle_pings_and_cancels() -> None:
    async def _run() -> None:
        bridge = _FakeOverlayBridge()
        _state.configure(bridge, "/tmp/rei-test")
        _state.set_loop(asyncio.get_running_loop())
        closed: list[bool] = []

        class _TestHandle(_state.LeasedHandle):
            async def _on_close(self) -> None:
                closed.append(True)

        async with _TestHandle("display", "s1", ping_interval_s=0.05):
            await asyncio.sleep(0.13)
        pings = [c for c in bridge.calls if c[0] == "leasePing"]
        assert len(pings) >= 2
        assert pings[0][1] == ("display", "s1")
        assert closed == [True]

    asyncio.run(_run())
