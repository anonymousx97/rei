from __future__ import annotations

import inspect
import json
from collections.abc import AsyncIterator, Callable
from typing import Any, Self

from . import _state, notifications, overlay, screen
from .errors import ActionFailed, AdapterError, ContextMismatch
from .types import Chat, Command, ContextMatch, Message


class DisplayHandle(_state.LeasedHandle):
    """Async context manager and live handle for the floating status/progress pill."""

    def __init__(self, session_id: str, initial_text: str | None = None) -> None:
        super().__init__(lease_kind="display", lease_key=session_id, leased=True)
        self._session_id = session_id
        self._initial_text = initial_text

    async def show(self, text: str) -> None:
        if self._closed:
            return
        self._ensure_heartbeat()
        await _state.invoke("ctxDisplay", self._session_id, str(text), -1.0, -1.0, action="display.show")

    async def progress(self, text: str, current: float, total: float) -> None:
        if self._closed:
            return
        self._ensure_heartbeat()
        await _state.invoke(
            "ctxDisplay",
            self._session_id,
            str(text),
            float(current),
            float(total),
            action="display.progress",
        )

    async def hide(self) -> None:
        await self.close()

    async def _on_close(self) -> None:
        await _state.invoke("ctxDisplayHide", self._session_id, action="display.hide")

    async def __aenter__(self) -> Self:
        self._ensure_heartbeat()
        if self._initial_text is not None:
            await self.show(self._initial_text)
        return self


class NotifyHandle:
    def __init__(self, notif_id: str, ctx: Context) -> None:
        self.id = notif_id
        self._ctx = ctx

    async def edit(self, text: str, clear_input: bool = False, mark_done: bool = False) -> NotifyHandle:
        await self._ctx.notify_context_changed(text, clear_input=clear_input, mark_done=mark_done, edit_id=self.id)
        return self

    def __str__(self) -> str:
        return self.id


def _encode_reply(reply: Message | dict[str, Any] | None) -> str | None:
    if reply is None:
        return None
    msg = Message.from_reply_dict(reply)
    if msg is None:
        raise ActionFailed(action="send", reason="invalid_reply")
    return json.dumps(msg.to_reply_dict(), ensure_ascii=False)


class Context:
    """Base app-agnostic command context.

    App adapters under `adapters/<package>.py` subclass `Context` to override
    `read_messages()`, `find_messages()`, `scroll()`, and `reply_to()`.
    """

    def __init__(self, meta: dict[str, Any], module_id: str) -> None:
        self._module_id = module_id
        self._acted = False
        self.id: str = str(meta["id"])
        self.package: str = str(meta["package"])
        self.app_name: str = str(meta.get("app_name") or self.package)
        self.cmd: Command = Command(
            meta["cmd"],
            prefix=meta.get("prefix", ""),
            suffix=meta.get("suffix"),
        )
        self.before: str = meta.get("before", "")
        self.after: str = meta.get("after", "")
        self.chat: Chat = Chat.from_dict(meta.get("chat"), package=self.package, ctx=self)
        self.reply_to_message: Message | None = Message.from_reply_dict(
            meta.get("reply"),
            chat=self.chat,
            ctx=self,
        )
        self.is_reply: bool = bool(meta.get("is_reply", False)) or self.reply_to_message is not None
        args_text = meta.get("text", "")
        raw_text = meta["raw"] if meta.get("raw") is not None else args_text
        self.message: Message = Message(
            text=raw_text,
            input=args_text,
            chat=self.chat,
            reply_to_message=self.reply_to_message,
            _ctx=self,
        )
        self.dump: screen.Snapshot | None = screen.parse_snapshot(meta.get("dump"))

    @property
    def acted(self) -> bool:
        return self._acted

    @property
    def paused(self) -> bool:
        return _state.is_paused_cached()

    async def is_context_changed(self) -> bool:
        bridge = _state.get_bridge()
        if hasattr(bridge, "is_context_changed"):
            return bool(await bridge.is_context_changed(self.id))
        res = bridge.isContextChanged(self.id)
        return bool(await res if inspect.isawaitable(res) else res)

    @property
    def text(self) -> str:
        """Raw text including the command trigger."""
        return self.message.text

    @property
    def input(self) -> str:
        """Command arguments without the trigger."""
        return self.message.input

    @property
    def filtered(self) -> str:
        """Command arguments without the trigger and leading-line flags."""
        return self.message.filtered

    @property
    def text_list(self) -> list[str]:
        """Raw text split in full via str.split()."""
        return self.message.text_list

    @property
    def flags(self) -> list[str]:
        return self.message.flags

    def get_flag_value(self, flag: str) -> str | None:
        return self.message.get_flag_value(flag)

    @property
    def reply_text(self) -> str:
        return self.reply_to_message.text if self.reply_to_message is not None else ""

    @property
    def reply_text_list(self) -> list[str]:
        return self.reply_to_message.text_list if self.reply_to_message is not None else []

    @property
    def chat_id(self) -> str | None:
        return self.chat.key

    @property
    def task_id(self) -> str:
        return f"{self.chat.key or self.package}-{self.id}"

    async def invoke(
        self,
        method_name: str,
        *args: Any,
        action: str = "",
        mutates: bool = False,
        check_paused: bool = True,
        check_context: bool = False,
    ) -> Any:
        """Centralized async bridge invocation for Context methods; always raises SdkError on failure."""
        act = action or method_name
        if check_context and await self.is_context_changed():
            raise ContextMismatch(action=act, cmd=self.cmd, chat=self.chat, reason="context_changed")
        result = await _state.invoke(method_name, *args, action=act, check_paused=check_paused)
        if mutates:
            self._acted = True
        return result

    def __str__(self) -> str:
        data = {
            "id": self.id,
            "package": self.package,
            "app_name": self.app_name,
            "cmd": str(self.cmd),
            "prefix": self.cmd.prefix,
            "suffix": self.cmd.suffix,
            "text": self.text,
            "input": self.input,
            "before": self.before,
            "after": self.after,
            "chat": self.chat.to_dict(),
            "chat_id": self.chat_id,
            "task_id": self.task_id,
            "is_reply": self.is_reply,
            "reply_to_message": (self.reply_to_message.to_dict() if self.reply_to_message is not None else None),
            "dump": f"<Snapshot count={self.dump.count}>" if self.dump is not None else None,
        }
        return json.dumps(data, indent=2, ensure_ascii=False, default=str)

    async def insert(self, text: str, clear_input: bool = False, mark_done: bool = False) -> Any:
        return await self.invoke(
            "ctxInsert",
            self._module_id,
            self.id,
            str(text),
            bool(clear_input),
            bool(mark_done),
            action="insert",
            mutates=True,
        )

    async def send(
        self,
        text: str,
        clear_input: bool = False,
        mark_done: bool = False,
        reply: Message | dict[str, Any] | None = None,
        confirm: bool = True,
    ) -> Any:
        reply_json = _encode_reply(reply)
        return await self.invoke(
            "ctxSend",
            self._module_id,
            self.id,
            str(text),
            bool(clear_input),
            bool(mark_done),
            reply_json,
            bool(confirm),
            action="send",
            mutates=True,
        )

    def _build_notify_title(self) -> str:
        return " · ".join(p for raw in (self.cmd, self.chat.key, self.app_name) if raw and (p := raw.strip()))

    async def notify(
        self,
        body: str,
        *,
        sub_text: str | None = None,
        big_text: str | None = None,
        progress: tuple[int, int, bool] | None = None,
        ongoing: bool = False,
        auto_cancel: bool = True,
        silent: bool = True,
        buttons: list[notifications.NotificationButton | tuple[str, Callable[[], Any]]] | None = None,
        on_tap: Callable[[], Any] | None = None,
        on_dismiss: Callable[[], Any] | None = None,
        notif_id: notifications.NotificationHandle | int | None = None,
    ) -> notifications.NotificationHandle:
        """Show a notification with title auto-filled from trigger/cmd, app name, and window title."""
        return await notifications.show_notification(
            title=self._build_notify_title(),
            body=str(body),
            sub_text=sub_text,
            big_text=big_text,
            progress=progress,
            ongoing=ongoing,
            auto_cancel=auto_cancel,
            silent=silent,
            buttons=buttons,
            on_tap=on_tap,
            on_dismiss=on_dismiss,
            notif_id=notif_id,
        )

    async def notify_context_changed(
        self,
        text: str,
        clear_input: bool = False,
        mark_done: bool = False,
        edit_id: NotifyHandle | str | None = None,
    ) -> NotifyHandle:
        """Save RAM-only text to a deferred Insert/Copy notification marked as chat changed."""
        raw_edit = edit_id.id if isinstance(edit_id, NotifyHandle) else edit_id
        notif_id = await self.invoke(
            "ctxNotify",
            self._module_id,
            self.id,
            str(text),
            bool(clear_input),
            bool(mark_done),
            raw_edit,
            action="notify_context_changed",
            mutates=True,
            check_paused=bool(clear_input),
        )
        if not notif_id:
            raise ActionFailed(
                action="notify_context_changed",
                cmd=self.cmd,
                chat=self.chat,
                reason="notify_failed",
            )
        return NotifyHandle(str(notif_id), self)

    async def clear_input(self) -> bool:
        return bool(await self.invoke("ctxClearInput", self._module_id, self.id, action="clear_input", mutates=True))

    async def set_text(self, text: str, undo_text: str | None = None) -> bool:
        return bool(
            await self.invoke(
                "ctxSetText",
                self._module_id,
                self.id,
                str(text),
                undo_text,
                action="set_text",
                mutates=True,
            )
        )

    async def paste(self, keep_prefix: str = "", undo_text: str | None = None) -> bool:
        return bool(
            await self.invoke(
                "ctxPaste",
                self._module_id,
                self.id,
                str(keep_prefix),
                undo_text,
                action="paste",
                mutates=True,
            )
        )

    async def undo(self, current_text: str = "") -> bool:
        return bool(
            await self.invoke(
                "ctxUndo",
                self._module_id,
                self.id,
                str(current_text),
                action="undo",
                mutates=True,
            )
        )

    async def fg(self, preceding_text: str = "") -> Any:
        return await self.invoke(
            "ctxFg",
            self._module_id,
            self.id,
            str(preceding_text),
            action="fg",
            mutates=True,
        )

    def display(self, text: str | None = None) -> DisplayHandle:
        """Create an async display handle for live pill text/progress updates.

        Defaults initial text to `"<cmd>: working..."` when omitted.
        """
        initial = f"{self.cmd}: working..." if text is None else text
        return DisplayHandle(self.id, initial_text=initial)

    @property
    def overlay(self) -> Any:
        """Shortcut to `sdk.overlay` for drawing custom HTML-like overlays in this session."""
        return overlay

    async def is_same_chat(self) -> ContextMatch:
        raw = await self.invoke(
            "ctxIsSameChat",
            self._module_id,
            self.id,
            action="is_same_chat",
            check_paused=False,
        )
        return ContextMatch.from_raw(raw)

    async def snapshot(
        self,
        raw: bool = False,
        tree: bool = False,
        max_nodes: int = 600,
        max_depth: int = 40,
        include_ref: bool = True,
    ) -> screen.Snapshot:
        return await screen.snapshot(
            raw=raw,
            tree=tree,
            max_nodes=max_nodes,
            max_depth=max_depth,
            expected_package=self.package,
            include_ref=include_ref,
        )

    # ---- App-specific hooks (overridden by adapters/<package>.py) ----

    def _no_adapter(self, hook: str) -> AdapterError:
        from . import loader

        err = loader.get_adapter_error(self.package)
        reason = f"adapter_load_failed: {err}" if err else f"not_implemented_for_{self.package}"
        return AdapterError(
            action=hook,
            cmd=self.cmd,
            chat=self.chat,
            reason=reason,
        )

    async def read_messages(self, snap: screen.Snapshot | None = None) -> list[Message]:
        raise self._no_adapter("read_messages")

    def scroll(self, steps: int = 3, direction: str = "backward") -> AsyncIterator[screen.Snapshot]:
        raise self._no_adapter("scroll")

    def find_messages(
        self,
        query: str | None = None,
        *,
        limit: int | None = None,
        search_limit: int = 50,
        scroll: bool = True,
        regex: bool = False,
        budget_ms: int | None = None,
    ) -> AsyncIterator[Message]:
        raise self._no_adapter("find_messages")

    async def find_message(self, query: str | None = None, **kwargs: Any) -> Message | None:
        kwargs["limit"] = 1
        async for msg in self.find_messages(query, **kwargs):
            return msg
        return None

    async def reply_to(
        self,
        message: Message,
        text: str,
        clear_input: bool = False,
        mark_done: bool = False,
        confirm: bool = True,
    ) -> Any:
        raise self._no_adapter("reply_to")
