# Errors (`sdk.errors`)

Source: [`app/src/main/python/sdk/errors.py`](../../../app/src/main/python/sdk/errors.py)

Typed exception hierarchy mapped 1-to-1 from Kotlin `HostBridge` error codes. Carries only safe metadata (`code`, `action`, `cmd`, `chat`, `reason`) — never user text or secrets.

## `SdkError` & Subclasses

Base exception and all mapped subclasses raised by `ctx.*` and `sdk.*` calls.

```python
class SdkError(Exception):
    code: str = "sdk_error"

    def __init__(
        self,
        action: str = "",     # failing SDK/bridge action label
        cmd: str = "",        # command name
        chat: Any = None,     # chat dict or label (uses dict["key"] if dict)
        reason: str = "",     # safe short reason (defaults to self.code)
    ) -> None:
        try:
            await ctx.send("Hello")
        except sdk.errors.SendRejected:
            return
        except sdk.errors.ServicePaused:
            return
        except sdk.errors.SdkError as exc:
            sdk.log.warning("code=%s action=%s reason=%s", exc.code, exc.action, exc.reason)

# Hierarchy & mapped HostBridge error codes (ERROR_MAP):
# SdkError                        ("sdk_error")
# ├── PermissionDenied            ("permission_denied")
# │   ├── ServicePaused           ("paused", "service_disconnected")
# │   ├── AppNotAllowed           ("app_not_allowed")
# │   ├── SendNotEnabled          ("send_not_enabled")
# │   ├── SendRejected            ("send_rejected")
# │   ├── PasswordFieldBlocked    ("password_field")
# │   ├── StoragePermissionError  ("storage_permission")
# │   └── PathDenied              ("path_denied")
# ├── ContextMismatch             ("context_mismatch")
# ├── SessionExpired              ("session_expired")
# ├── InputChanged                ("input_changed")
# ├── ReplyAttachFailed           ("reply_attach_failed")
# ├── WindowUnavailable           ("window_unavailable")
# ├── ActionFailed                ("action_failed", "main_thread", "invalid_args")
# ├── WaitTimeout                 ("wait_timeout")
# ├── ScreenshotError             ("screenshot_error")
# ├── MemNotFound                 ("mem_not_found")
# ├── QuotaExceeded               ("quota_exceeded")
# ├── AdapterError                ("adapter_error")
# └── DependencyError             ("dependency_error")
```

## `make_error` & `raise_for_error`

Factory and helper that translate a Kotlin error code string via `ERROR_MAP` (falling back to `ActionFailed`).

```python
def make_error(
    code: str,         # key in ERROR_MAP; unknown codes map to ActionFailed
    action: str = "",
    cmd: str = "",
    chat: Any = None,
    reason: str = "",  # defaults to code when empty
) -> SdkError:
    err = sdk.errors.make_error("app_not_allowed", action="snapshot", cmd="dump")

def raise_for_error(
    code: str,
    action: str = "",
    cmd: str = "",
    chat: Any = None,
    reason: str = "",
) -> None:             # always raises make_error(...)
    sdk.errors.raise_for_error("paused", action="sleep", cmd="countdown")
```
