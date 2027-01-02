from __future__ import annotations

import asyncio
import json
import shutil
from pathlib import Path

import pytest
import sdk
from sdk import dispatcher, loader

DUMPS_DIR = Path(__file__).resolve().parents[2] / "dumps"
ADAPTER_SRC = Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "python" / "adapters" / "com.whatsapp.py"


def _load_dump_tree(path: Path) -> dict:
    lines = [ln for ln in path.read_text(encoding="utf-8").splitlines() if ln.strip()]
    if not lines:
        raise AssertionError(f"Empty dump file: {path}")
    first = json.loads(lines[0])
    if "nodes" in first and "package" in first:
        return first
    nodes = []
    for raw in lines[1:]:
        n = json.loads(raw)
        b = n.get("b") or [0, 0, 0, 0]
        flags = set(n.get("f") or ())
        nodes.append(
            {
                "ref": n.get("ref"),
                "depth": n.get("d", 0),
                "parent": n.get("p"),
                "id": n.get("id"),
                "class": n.get("cls"),
                "text": n.get("text"),
                "desc": n.get("desc"),
                "hint": n.get("hint"),
                "bounds": {"left": b[0], "top": b[1], "right": b[2], "bottom": b[3]},
                "actions": n.get("a") or [],
                "clickable": "click" in flags,
                "longClickable": "long" in flags,
                "editable": "edit" in flags,
                "scrollable": "scroll" in flags,
                "focusable": "focusable" in flags,
                "focused": "focused" in flags,
                "selected": "selected" in flags,
                "visible": "invisible" not in flags,
            }
        )
    return {
        "package": first.get("pkg"),
        "truncated": False,
        "count": len(nodes),
        "nodes": nodes,
    }


@pytest.mark.parametrize(
    "dump_name",
    [
        "group_reply.jsonl",
        "whatsapp-dm-with-reply.jsonl",
        "whatsapp-dm-floating-with-reply.jsonl",
    ],
)
def test_whatsapp_adapter_replays_real_dumps(fake_bridge, tmp_path: Path, dump_name: str):
    async def _run():
        dump_file = DUMPS_DIR / dump_name
        if not dump_file.is_file():
            pytest.skip(f"Missing dump {dump_name}")

        shutil.copy2(ADAPTER_SRC, tmp_path / "adapters" / "com.whatsapp.py")
        tree = _load_dump_tree(dump_file)
        fake_bridge.snapshot_data = tree

        ctx_cls = loader.get_context_class("com.whatsapp")
        assert issubclass(ctx_cls, sdk.Context)
        assert ctx_cls is not sdk.Context

        ctx_raw = await loader.call_adapter("com.whatsapp", "extract_context")
        assert ctx_raw is not None
        extracted = json.loads(ctx_raw)
        assert extracted["structured"] is True
        assert extracted["key"]

        # Passing a pre-captured snapshot JSON avoids a redundant bridge snapshot call.
        calls_before = len(fake_bridge.calls)
        ctx_reused_raw = await loader.call_adapter("com.whatsapp", "extract_context", json.dumps(tree))
        assert json.loads(ctx_reused_raw) == extracted
        assert [c for c in fake_bridge.calls[calls_before:] if c[0] == "snapshot"] == []

        send_raw = await loader.call_adapter("com.whatsapp", "before_send")
        if send_raw is not None:
            assert "bounds" in json.loads(send_raw)

        ctx = ctx_cls(
            meta={"id": "wa-1", "cmd": "test", "package": "com.whatsapp", "chat": {"key": extracted["key"]}},
            module_id="m1",
        )
        msgs = await ctx.read_messages()
        assert isinstance(msgs, list)
        if msgs:
            assert isinstance(msgs[0], sdk.Message)
            assert isinstance(msgs[0].chat, sdk.Chat)

    asyncio.run(_run())


def test_whatsapp_context_dispatch_find_messages_and_reply(fake_bridge, tmp_path: Path):
    async def _run():
        shutil.copy2(ADAPTER_SRC, tmp_path / "adapters" / "com.whatsapp.py")
        page1 = {
            "package": "com.whatsapp",
            "count": 4,
            "nodes": [
                {
                    "ref": 1,
                    "id": "com.whatsapp:id/conversation_contact_name",
                    "text": "Alice",
                    "bounds": {"left": 0, "top": 0, "right": 200, "bottom": 60},
                },
                {
                    "ref": 2,
                    "id": "android:id/list",
                    "scrollable": True,
                    "bounds": {"left": 0, "top": 60, "right": 1080, "bottom": 1800},
                },
                {
                    "ref": 3,
                    "parent": 2,
                    "id": "com.whatsapp:id/conversation_row_text",
                    "bounds": {"left": 0, "top": 200, "right": 1000, "bottom": 320},
                },
                {
                    "ref": 4,
                    "parent": 3,
                    "id": "com.whatsapp:id/message_text",
                    "text": "target hit",
                    "bounds": {"left": 20, "top": 210, "right": 500, "bottom": 290},
                },
            ],
        }
        fake_bridge.snapshot_data = page1

        with dispatcher.registration_scope("wa_mod", False):
            s = sdk.app.session("com.whatsapp")
            seen = {}

            @s.cmd("findit")
            async def findit(ctx):
                seen["is_subclass"] = type(ctx) is not sdk.Context
                hit = await ctx.find_message("target", scroll=False)
                seen["hit"] = hit
                assert hit is not None
                await hit.reply("got it")

        cmd_id = dispatcher.build_index(".")["triggers"][0]["cmd_id"]
        out = json.loads(
            await dispatcher.dispatch_command(
                cmd_id,
                json.dumps({"id": "wa-2", "cmd": "findit", "package": "com.whatsapp", "chat": {"key": "Alice"}}),
            )
        )
        assert out["ok"] is True
        assert seen["is_subclass"] is True
        assert isinstance(seen["hit"], sdk.Message)
        assert seen["hit"].text == "target hit"
        assert seen["hit"].input == "target hit"
        assert seen["hit"].index == 1
        assert any(c[0] == "ctxSend" and c[1][1] == "got it" and c[1][4] is not None for c in fake_bridge.calls)

    asyncio.run(_run())


def test_whatsapp_click_send_waits_for_mic_to_send_flip_and_commits(fake_bridge, tmp_path: Path):
    async def _run():
        shutil.copy2(ADAPTER_SRC, tmp_path / "adapters" / "com.whatsapp.py")
        mic_snap = {
            "package": "com.whatsapp",
            "count": 1,
            "nodes": [
                {
                    "ref": 10,
                    "id": "com.whatsapp:id/send",
                    "desc": "Voice message",
                    "clickable": True,
                    "enabled": True,
                    "visible": True,
                    "bounds": {"left": 900, "top": 1700, "right": 1000, "bottom": 1800},
                },
            ],
        }
        send_snap = {
            "package": "com.whatsapp",
            "count": 1,
            "nodes": [
                {
                    "ref": 11,
                    "id": "com.whatsapp:id/send",
                    "desc": "Send",
                    "clickable": True,
                    "enabled": True,
                    "visible": True,
                    "bounds": {"left": 900, "top": 1700, "right": 1000, "bottom": 1800},
                },
            ],
        }
        fake_bridge.snapshot_data = mic_snap
        pre_raw = await loader.call_adapter("com.whatsapp", "before_send")
        assert pre_raw is not None
        assert json.loads(pre_raw)["desc"] == "Voice message"

        # Flip button from Mic -> Send and ensure click_send calls ctxCommitSend with the new ref.
        fake_bridge.snapshot_data = send_snap
        res = await loader.call_adapter("com.whatsapp", "click_send", "sess-send", "m1", "hello", pre_raw)
        assert res == "sent"
        assert (
            "ctxCommitSend",
            ("adapter:com.whatsapp:click_send", "m1", "sess-send", 11, "hello"),
        ) in fake_bridge.calls

    asyncio.run(_run())


def test_whatsapp_confirm_send_presents_three_options(fake_bridge, tmp_path: Path):
    async def _run():
        shutil.copy2(ADAPTER_SRC, tmp_path / "adapters" / "com.whatsapp.py")
        fake_bridge.next_responses["showDialog"] = fake_bridge._ok(
            json.dumps({"choice": "insert", "text": "edited text"})
        )
        raw = await loader.call_adapter(
            "com.whatsapp",
            "confirm_send",
            "reply",
            "hello world",
            "Alice",
            json.dumps({"sender": "Alice", "snippet": "hey"}),
        )
        assert json.loads(raw) == {"choice": "insert", "text": "edited text"}
        spec = next(c[1][1] for c in fake_bridge.calls if c[0] == "showDialog")
        assert spec["via"] == "ime"
        assert spec["editable"] is False
        assert [b["id"] for b in spec["buttons"]] == ["reject", "insert", "allow"]
        assert "Alice" in spec["subtitle"]
        assert "hey" in spec["details"]

    asyncio.run(_run())


def test_adapter_load_error_surfaces_in_context_error_and_before_insert_trimmed(fake_bridge, tmp_path: Path):
    async def _run():
        broken = tmp_path / "adapters" / "com.broken.app.py"
        broken.write_text("def oops(:\n", encoding="utf-8")
        ctx_cls = loader.get_context_class("com.broken.app")
        assert ctx_cls is sdk.Context
        ctx = ctx_cls(meta={"id": "e1", "cmd": "ping", "package": "com.broken.app"}, module_id="m1")
        with pytest.raises(sdk.errors.AdapterError) as exc_info:
            await ctx.read_messages()
        assert "adapter_load_failed" in exc_info.value.reason

        shutil.copy2(ADAPTER_SRC, tmp_path / "adapters" / "com.whatsapp.py")
        fake_bridge.snapshot_data = {
            "package": "com.whatsapp",
            "count": 2,
            "nodes": [
                {
                    "ref": 1,
                    "id": "com.whatsapp:id/conversation_contact_name",
                    "text": "Alice",
                    "bounds": {"left": 0, "top": 0, "right": 200, "bottom": 60},
                },
                {
                    "ref": 2,
                    "id": "android:id/list",
                    "scrollable": True,
                    "bounds": {"left": 0, "top": 60, "right": 1080, "bottom": 1800},
                },
            ],
        }
        res = await loader.call_adapter(
            "com.whatsapp", "before_insert", "Alice", "dm", json.dumps({"snippet": "missing"}), 0
        )
        assert res == "warn:not_found"

    asyncio.run(_run())
