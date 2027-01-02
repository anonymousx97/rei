from __future__ import annotations

import asyncio

import pytest
from sdk import errors
from sdk.context import Context


@pytest.mark.parametrize(
    ("code", "expected_cls"),
    [
        ("paused", errors.ServicePaused),
        ("service_disconnected", errors.ServicePaused),
        ("app_not_allowed", errors.AppNotAllowed),
        ("send_not_enabled", errors.SendNotEnabled),
        ("send_rejected", errors.SendRejected),
        ("password_field", errors.PasswordFieldBlocked),
        ("storage_permission", errors.StoragePermissionError),
        ("path_denied", errors.PathDenied),
        ("context_mismatch", errors.ContextMismatch),
        ("session_expired", errors.SessionExpired),
        ("input_changed", errors.InputChanged),
        ("reply_attach_failed", errors.ReplyAttachFailed),
        ("window_unavailable", errors.WindowUnavailable),
        ("action_failed", errors.ActionFailed),
        ("wait_timeout", errors.WaitTimeout),
        ("screenshot_error", errors.ScreenshotError),
        ("mem_not_found", errors.MemNotFound),
        ("quota_exceeded", errors.QuotaExceeded),
        ("adapter_error", errors.AdapterError),
        ("dependency_error", errors.DependencyError),
    ],
)
def test_raise_for_error_maps_all_kotlin_codes(code: str, expected_cls: type[errors.SdkError]):
    with pytest.raises(expected_cls) as exc_info:
        errors.raise_for_error(code, action="test", cmd="ping", chat={"key": "c1"}, reason=code)
    assert isinstance(exc_info.value, errors.SdkError)
    assert "c1" in str(exc_info.value)


def test_ctx_invoke_always_raises_sdk_errors(fake_bridge):
    async def _run():
        ctx = Context(meta={"id": "s1", "cmd": "hi", "package": "com.whatsapp", "chat": {"key": "k1"}}, module_id="m1")

        fake_bridge.next_responses["ctxInsert"] = fake_bridge._err("context_mismatch", "deferred")
        with pytest.raises(errors.ContextMismatch):
            await ctx.insert("hello")

        fake_bridge.next_responses["ctxSend"] = fake_bridge._err("send_not_enabled", "disabled")
        with pytest.raises(errors.SendNotEnabled):
            await ctx.send("hello")

        fake_bridge.paused = True
        with pytest.raises(errors.ServicePaused):
            await ctx.insert("blocked")

    asyncio.run(_run())


def test_base_context_app_hooks_raise_adapter_error(fake_bridge):
    async def _run():
        ctx = Context(meta={"id": "s2", "cmd": "hi", "package": "com.unknown.app"}, module_id="m1")
        with pytest.raises(errors.AdapterError):
            await ctx.read_messages()
        with pytest.raises(errors.AdapterError):
            ctx.scroll()
        with pytest.raises(errors.AdapterError):
            ctx.find_messages("abc")
        with pytest.raises(errors.AdapterError):
            await ctx.reply_to(ctx.message, "hi")

    asyncio.run(_run())
