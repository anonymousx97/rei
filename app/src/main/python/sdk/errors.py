from __future__ import annotations

from typing import Any


class SdkError(Exception):
    """Base error raised for Kotlin HostBridge or SDK failures.

    Carries only safe metadata (action/cmd/chat/reason) — never user text or secrets.
    """

    code = "sdk_error"

    def __init__(
        self,
        action: str = "",
        cmd: str = "",
        chat: Any = None,
        reason: str = "",
    ) -> None:
        self.action = action
        self.cmd = cmd
        self.chat = chat
        self.reason = reason or self.code
        super().__init__(self._format_message())

    def _format_message(self) -> str:
        parts: list[str] = [self.reason]
        if self.action:
            parts.append(f"action={self.action}")
        if self.cmd:
            parts.append(f"cmd={self.cmd}")
        if self.chat is not None:
            chat_key = self.chat.get("key") if isinstance(self.chat, dict) else self.chat
            if chat_key:
                parts.append(f"chat={chat_key}")
        return " | ".join(parts)


class PermissionDenied(SdkError):
    code = "permission_denied"


class ServicePaused(PermissionDenied):
    code = "paused"


class AppNotAllowed(PermissionDenied):
    code = "app_not_allowed"


class SendNotEnabled(PermissionDenied):
    code = "send_not_enabled"


class SendRejected(PermissionDenied):
    code = "send_rejected"


class PasswordFieldBlocked(PermissionDenied):
    code = "password_field"


class StoragePermissionError(PermissionDenied):
    code = "storage_permission"


class PathDenied(PermissionDenied):
    code = "path_denied"


class ContextMismatch(SdkError):
    code = "context_mismatch"


class SessionExpired(SdkError):
    code = "session_expired"


class InputChanged(SdkError):
    code = "input_changed"


class ReplyAttachFailed(SdkError):
    code = "reply_attach_failed"


class WindowUnavailable(SdkError):
    code = "window_unavailable"


class ActionFailed(SdkError):
    code = "action_failed"


class WaitTimeout(SdkError):
    code = "wait_timeout"


class ScreenshotError(SdkError):
    code = "screenshot_error"


class MemNotFound(SdkError):
    code = "mem_not_found"


class QuotaExceeded(SdkError):
    code = "quota_exceeded"


class AdapterError(SdkError):
    code = "adapter_error"


class DependencyError(SdkError):
    code = "dependency_error"


_ERROR_CLASSES: tuple[type[SdkError], ...] = (
    ServicePaused,
    AppNotAllowed,
    SendNotEnabled,
    SendRejected,
    PasswordFieldBlocked,
    StoragePermissionError,
    PathDenied,
    ContextMismatch,
    SessionExpired,
    InputChanged,
    ReplyAttachFailed,
    WindowUnavailable,
    ActionFailed,
    WaitTimeout,
    ScreenshotError,
    MemNotFound,
    QuotaExceeded,
    AdapterError,
    DependencyError,
)

ERROR_MAP: dict[str, type[SdkError]] = {
    **{cls.code: cls for cls in _ERROR_CLASSES},
    "service_disconnected": ServicePaused,
    "main_thread": ActionFailed,
    "invalid_args": ActionFailed,
}


def make_error(
    code: str,
    action: str = "",
    cmd: str = "",
    chat: Any = None,
    reason: str = "",
) -> SdkError:
    cls = ERROR_MAP.get(code, ActionFailed)
    return cls(action=action, cmd=cmd, chat=chat, reason=reason or code)


def raise_for_error(
    code: str,
    action: str = "",
    cmd: str = "",
    chat: Any = None,
    reason: str = "",
) -> None:
    raise make_error(code, action=action, cmd=cmd, chat=chat, reason=reason)
