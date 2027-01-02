from __future__ import annotations

import asyncio
import json
from enum import IntEnum

import pytest
import sdk
from sdk import dispatcher, notifications


def test_sdk_exports_and_enums():
    assert callable(sdk.node_action)
    assert callable(sdk.global_action)
    assert callable(sdk.to_thread)
    assert issubclass(sdk.ACTIONS, IntEnum)
    assert issubclass(sdk.GLOBAL, IntEnum)
    assert sdk.ContextMatch.STRONG == "STRONG"


def test_uses_global_prefix_flag_in_index(fake_bridge):
    with dispatcher.registration_scope("pfx_mod", False):
        sess = sdk.app.session("*")

        @sess.cmd("global_cmd")
        async def global_cmd(ctx):
            await ctx.insert("g")

        @sess.cmd("fixed_cmd", prefix="#")
        async def fixed_cmd(ctx):
            await ctx.insert("f")

    index = dispatcher.build_index(".")
    by_cmd = {t["cmd"]: t for t in index["triggers"]}
    assert by_cmd["global_cmd"]["uses_global_prefix"] is True
    assert by_cmd["global_cmd"]["prefix"] == "."
    assert by_cmd["fixed_cmd"]["uses_global_prefix"] is False
    assert by_cmd["fixed_cmd"]["prefix"] == "#"


def test_decorators_build_index_and_sync_async_dispatch(fake_bridge):
    async def _run():
        with dispatcher.registration_scope("demo_mod", False):
            sess = sdk.app.session("com.whatsapp")

            # Sync handler auto-wrapped into asyncio.to_thread() by dispatcher.
            @sess.cmd("hi", prefix=".", match="start")
            def hi(ctx):
                sdk.toast(f"hi {ctx.input}")

            @sess.cmd("async_hi", prefix="!")
            async def async_hi(ctx):
                await asyncio.sleep(0)
                await ctx.insert("async ok")

            @sess.on("window_changed")
            def on_win(event):
                assert isinstance(event, sdk.Event)
                sdk.toast(event.payload.get("package", ""))

        index = dispatcher.build_index(".")
        assert len(index["triggers"]) == 2
        assert index["events"] == {"com.whatsapp": ["window_changed"]}

        sync_cmd = next(t for t in index["triggers"] if t["cmd"] == "hi")
        res1 = json.loads(
            await dispatcher.dispatch_command(
                sync_cmd["cmd_id"],
                json.dumps(
                    {
                        "id": "sess-1",
                        "cmd": "hi",
                        "raw": ".hi world",
                        "text": "world",
                        "package": "com.whatsapp",
                    }
                ),
            )
        )
        assert res1["ok"] is True
        assert ("toast", ("hi world",)) in fake_bridge.calls
        assert "sess-1" in fake_bridge.cleared_owners

        async_cmd = next(t for t in index["triggers"] if t["cmd"] == "async_hi")
        res2 = json.loads(
            await dispatcher.dispatch_command(
                async_cmd["cmd_id"],
                json.dumps({"id": "sess-2", "cmd": "async_hi", "text": "", "package": "com.whatsapp"}),
            )
        )
        assert res2["ok"] is True
        assert ("ctxInsert", ("sess-2", "async ok", False, False)) in fake_bridge.calls
        assert "sess-2" in fake_bridge.cleared_owners

        ev_res = json.loads(
            await dispatcher.dispatch_event("com.whatsapp", "window_changed", json.dumps({"package": "com.whatsapp"}))
        )
        assert ev_res["ok"] is True
        assert ("toast", ("com.whatsapp",)) in fake_bridge.calls

    asyncio.run(_run())


def test_live_ctx_paused_and_context_changed_properties(fake_bridge):
    async def _run():
        with dispatcher.registration_scope("live_mod", False):
            sess = sdk.app.session("*")
            observed = {}

            @sess.cmd("check")
            async def check(ctx):
                observed["p1"] = ctx.paused
                observed["c1"] = await ctx.is_context_changed()
                observed["same"] = await ctx.is_same_chat()
                fake_bridge.paused = True
                fake_bridge.context_changed = True
                observed["p2"] = ctx.paused
                observed["c2"] = await ctx.is_context_changed()

        index = dispatcher.build_index(".")
        cmd_id = index["triggers"][0]["cmd_id"]
        await dispatcher.dispatch_command(
            cmd_id, json.dumps({"id": "sess-live", "cmd": "check", "package": "com.whatsapp"})
        )
        assert observed == {
            "p1": False,
            "c1": False,
            "same": sdk.ContextMatch.STRONG,
            "p2": True,
            "c2": True,
        }

    asyncio.run(_run())


def test_message_text_input_filtered_flags_and_chat(fake_bridge):
    async def _run():
        with dispatcher.registration_scope("props_mod", False):
            sess = sdk.app.session("*")
            seen = {}

            @sess.cmd("echo", prefix=".")
            async def echo(ctx):
                msg = ctx.message
                seen["text"] = msg.text
                seen["input"] = msg.input
                seen["text_list"] = msg.text_list
                seen["flags"] = msg.flags
                seen["flag_val"] = msg.get_flag_value("-n")
                seen["missing_flag"] = msg.get_flag_value("-z")
                seen["filtered"] = msg.filtered
                seen["reply_text"] = ctx.reply_to_message.text if ctx.reply_to_message else ""
                seen["reply_words"] = ctx.reply_text_list
                seen["chat_id"] = ctx.chat.id
                seen["photo_bounds"] = ctx.chat.photo_bounds
                seen["task_id"] = ctx.task_id
                seen["str"] = json.loads(str(ctx))

        index = dispatcher.build_index(".")
        cmd_id = index["triggers"][0]["cmd_id"]
        res = json.loads(
            await dispatcher.dispatch_command(
                cmd_id,
                json.dumps(
                    {
                        "id": "s9",
                        "cmd": "echo",
                        "raw": ".echo -s -n 3 -5 hello world\n-notflag line2",
                        "text": "-s -n 3 -5 hello world\n-notflag line2",
                        "package": "com.whatsapp",
                        "chat": {
                            "key": "chat-42",
                            "has_pfp": True,
                            "photo_bounds": {"left": 10, "top": 20, "right": 90, "bottom": 100},
                        },
                        "reply": {"snippet": "quoted msg", "sender": "Alice"},
                    }
                ),
            )
        )
        assert res["ok"] is True
        assert seen["text"] == ".echo -s -n 3 -5 hello world\n-notflag line2"
        assert seen["input"] == "-s -n 3 -5 hello world\n-notflag line2"
        assert seen["text_list"] == [".echo", "-s", "-n", "3", "-5", "hello", "world", "-notflag", "line2"]
        assert seen["flags"] == ["-s", "-n"]
        assert seen["flag_val"] == "3"
        assert seen["missing_flag"] is None
        assert seen["filtered"] == "3 -5 hello world\n-notflag line2"
        assert seen["reply_text"] == "quoted msg"
        assert seen["reply_words"] == ["quoted", "msg"]
        assert seen["chat_id"] == "chat-42"
        assert seen["photo_bounds"] == sdk.Bounds(10, 20, 90, 100)
        assert seen["task_id"] == "chat-42-s9"
        assert seen["str"]["cmd"] == "echo"
        assert seen["str"]["chat_id"] == "chat-42"

    asyncio.run(_run())


def test_show_notification_and_callbacks(fake_bridge):
    async def _run():
        fired = []
        handle = await sdk.show_notification(
            "Download",
            "Starting...",
            sub_text="plugin",
            big_text="Long body text",
            progress=(25, 100, False),
            buttons=[
                ("Pause", lambda: fired.append("pause")),
                sdk.NotificationButton("Cancel", lambda: fired.append("cancel"), id="cancel"),
            ],
            on_tap=lambda: fired.append("tap"),
            on_dismiss=lambda: fired.append("dismiss"),
        )
        posted = next(c[1][1] for c in fake_bridge.calls if c[0] == "showNotification")
        assert "id" not in posted
        assert handle.id >= 50_000
        assert posted["title"] == "Download"
        assert posted["sub_text"] == "plugin"
        assert posted["big_text"] == "Long body text"
        assert posted["progress"] == {"current": 25, "max": 100, "indeterminate": False}
        assert len(posted["buttons"]) == 2

        edited = await handle.edit(body="Updated...")
        assert edited.id == handle.id
        posted_edit = [c[1][1] for c in fake_bridge.calls if c[0] == "showNotification"][-1]
        assert posted_edit["id"] == handle.id
        assert posted_edit["body"] == "Updated..."

        assert json.loads(await notifications.dispatch_callback(handle.id, "button", "btn_0"))["ok"] is True
        assert json.loads(await notifications.dispatch_callback(handle.id, "button", "cancel"))["ok"] is True
        assert json.loads(await notifications.dispatch_callback(handle.id, "tap"))["ok"] is True
        assert json.loads(await notifications.dispatch_callback(handle.id, "dismiss"))["ok"] is True
        assert fired == ["pause", "cancel", "tap", "dismiss"]

        # After dismiss, callbacks are cleared from RAM.
        assert json.loads(await notifications.dispatch_callback(handle.id, "button", "btn_0"))["ok"] is False

        await handle.cancel()
        assert ("cancelNotification", (handle.id,)) in fake_bridge.calls

    asyncio.run(_run())


def test_show_dialog_returns_selected_button_or_none(fake_bridge):
    async def _run():
        choice = await sdk.show_dialog(
            "Confirm",
            "Proceed?",
            subtitle="Details",
            buttons=[
                sdk.DialogButton("Reject", id="reject"),
                sdk.DialogButton("Allow", id="allow", primary=True),
            ],
        )
        assert choice == "allow"
        spec = next(c[1][1] for c in fake_bridge.calls if c[0] == "showDialog")
        assert spec["title"] == "Confirm"
        assert spec["subtitle"] == "Details"
        assert len(spec["buttons"]) == 2

        fake_bridge.next_responses["showDialog"] = fake_bridge._ok(None)
        assert await sdk.show_dialog("Cancelled") is None

        fake_bridge.next_responses["showDialog"] = fake_bridge._ok("ok")
        assert (
            await sdk.show_dialog(
                "Notice",
                "Body",
                header={"text": "H", "label": "App"},
                footer=None,
                via="ime",
            )
            == "ok"
        )
        spec2 = [c[1][1] for c in fake_bridge.calls if c[0] == "showDialog"][-1]
        assert spec2["header"] == {"text": "H", "label": "App"}
        assert "footer" in spec2 and spec2["footer"] is None
        assert spec2["via"] == "ime"

    asyncio.run(_run())


def test_sdk_env_is_read_only_and_scoped_to_module(fake_bridge):
    async def _run():
        from sdk import _state

        scope = _state.CallScope(owner_id="p1", module_id="my-plugin")
        with _state.use_scope(scope):
            fake_bridge.next_responses["envGet"] = fake_bridge._ok("secret-val")
            fake_bridge.next_responses["envKeys"] = fake_bridge._ok(["API_KEY", "BASE_URL"])
            assert await sdk.env.get("API_KEY") == "secret-val"
            assert await sdk.env.keys() == ["API_KEY", "BASE_URL"]
            fake_bridge.next_responses["envGet"] = fake_bridge._ok(None)
            assert await sdk.env.get("MISSING", "fallback") == "fallback"
        assert ("envGet", ("my-plugin", "API_KEY")) in fake_bridge.calls
        assert ("envKeys", ("my-plugin",)) in fake_bridge.calls
        assert not hasattr(sdk.env, "set")
        assert not hasattr(sdk.env, "delete")

    asyncio.run(_run())


def test_ctx_notify_wrapper_and_context_changed_and_empty_buttons_omitted(fake_bridge):
    async def _run():
        captured_cmd = {}
        with dispatcher.registration_scope("notif_mod", False):
            sess = sdk.app.session("*")

            @sess.cmd("ping_notif", prefix=".", suffix="$")
            async def ping_notif(ctx):
                captured_cmd["is_str"] = isinstance(ctx.cmd, str)
                captured_cmd["eq"] = ctx.cmd == "ping_notif"
                captured_cmd["prefix"] = ctx.cmd.prefix
                captured_cmd["suffix"] = ctx.cmd.suffix
                captured_cmd["with_trigger"] = ctx.cmd.with_trigger()
                captured_cmd["with_trigger_suffix"] = ctx.cmd.with_trigger(suffix=True)
                captured_cmd["has_trigger"] = hasattr(ctx, "trigger")
                await ctx.notify("Hello body")
                handle = await ctx.notify_context_changed("deferred text")
                await handle.edit("updated text")

        index = dispatcher.build_index(".")
        cmd_id = index["triggers"][0]["cmd_id"]
        res = json.loads(
            await dispatcher.dispatch_command(
                cmd_id,
                json.dumps(
                    {
                        "id": "sn-1",
                        "cmd": "ping_notif",
                        "prefix": ".",
                        "suffix": "$",
                        "package": "com.whatsapp",
                        "app_name": "WhatsApp",
                        "chat": {"key": "Alice"},
                    }
                ),
            )
        )
        assert res["ok"] is True
        assert captured_cmd == {
            "is_str": True,
            "eq": True,
            "prefix": ".",
            "suffix": "$",
            "with_trigger": ".ping_notif",
            "with_trigger_suffix": ".ping_notif$",
            "has_trigger": False,
        }
        show_spec = next(c[1][1] for c in fake_bridge.calls if c[0] == "showNotification")
        assert show_spec["title"] == "ping_notif · Alice · WhatsApp"
        assert show_spec["body"] == "Hello body"
        assert "buttons" not in show_spec
        ctx_notifies = [c for c in fake_bridge.calls if c[0] == "ctxNotify"]
        assert len(ctx_notifies) == 2
        assert ctx_notifies[0][1][1] == "deferred text"
        assert ctx_notifies[1][1][1] == "updated text"
        assert ctx_notifies[1][1][4] == "notif-1"

    asyncio.run(_run())


def test_ctx_display_default_show_progress_and_hide(fake_bridge):
    async def _run():
        with dispatcher.registration_scope("disp_mod", False):
            sess = sdk.app.session("com.whatsapp")

            @sess.cmd("dl", prefix=".", suffix="$")
            async def dl(ctx):
                async with ctx.display() as d:
                    await d.show("Starting")
                    await d.progress("Downloading", 5, 10)
                    await d.hide()
                    # Subsequent calls after hide are no-ops.
                    await d.show("Ignored")

        trigger = next(cid for cid, entry in dispatcher._commands.items() if entry.name == "dl")
        fake_bridge.calls.clear()
        out = json.loads(
            await dispatcher.dispatch_command(
                trigger,
                json.dumps(
                    {
                        "id": "d1",
                        "cmd": "dl",
                        "prefix": ".",
                        "suffix": "$",
                        "raw": ".dl$",
                        "text": "",
                        "package": "com.whatsapp",
                        "chat": {"key": "Alice"},
                    }
                ),
            )
        )
        assert out["ok"] is True
        display_calls = [c for c in fake_bridge.calls if c[0] in ("ctxDisplay", "ctxDisplayHide")]
        assert display_calls == [
            ("ctxDisplay", ("d1", "dl: working...", -1.0, -1.0)),
            ("ctxDisplay", ("d1", "Starting", -1.0, -1.0)),
            ("ctxDisplay", ("d1", "Downloading", 5.0, 10.0)),
            ("ctxDisplayHide", ("d1",)),
        ]

    asyncio.run(_run())


def test_pause_event_wakes_sleep_immediately(fake_bridge):
    import time

    from sdk import _state

    async def _run():
        _state.set_loop(asyncio.get_running_loop())
        _state.set_paused(False)
        assert await _state.is_paused() is False

        async def trigger_pause():
            await asyncio.sleep(0.05)
            _state.set_paused(True)

        task = asyncio.create_task(trigger_pause())
        try:
            start = time.monotonic()
            with pytest.raises(sdk.errors.ServicePaused):
                await sdk.sleep_ms(5000)
            elapsed = time.monotonic() - start
            assert elapsed < 1.0
            assert await _state.is_paused() is True
        finally:
            await task
            _state.set_paused(False)

    asyncio.run(_run())


def test_sdk_log_forwards_structured_records_and_trace(fake_bridge):
    from sdk import _state

    with _state.use_scope(_state.CallScope(owner_id="o1", module_id="my-plugin")):
        sdk.log.info("hello %s", "world")
        sdk.log.debug("detail=%d", 7)
        try:
            raise ValueError("bad input")
        except ValueError:
            sdk.log.exception("oops")
        sdk.get_logger("custom").warning("heads up")

    recs = [c[1] for c in fake_bridge.calls if c[0] == "logRecord"]
    assert len(recs) == 4
    assert recs[0][0] == "my-plugin" and recs[0][1] == "INFO" and recs[0][2] == "hello world" and recs[0][3] is False
    assert recs[1][0] == "my-plugin" and recs[1][1] == "DEBUG" and "detail=7" in recs[1][2] and recs[1][3] is True
    assert (
        recs[2][0] == "my-plugin"
        and recs[2][1] == "ERROR"
        and "oops" in recs[2][2]
        and "ValueError: bad input" in recs[2][4]
    )
    assert recs[3][0] == "custom" and recs[3][1] == "WARNING" and recs[3][2] == "heads up" and recs[3][3] is False
