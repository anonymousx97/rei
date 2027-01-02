# Notifications (`sdk.notifications`)

Source: [`app/src/main/python/sdk/notifications.py`](../../../app/src/main/python/sdk/notifications.py), [`app/src/main/java/com/anonymousx97/rei/session/SessionNotificationHelper.kt`](../../../app/src/main/java/com/anonymousx97/rei/session/SessionNotificationHelper.kt)

Posts customizable system notifications with optional progress bars, expandable text, up to 3 buttons, and RAM-only tap/dismiss callbacks (blocked when Global Pause is ON except `on_dismiss` cleanup).

## `NotificationButton`

Frozen dataclass describing an action button attached to a notification (max 3 buttons).

```python
@dataclass(frozen=True)
class NotificationButton:
    label: str                 # button text
    callback: Callable[[], Any]# sync or async handler stored in RAM
    id: str | None = None      # optional action id; defaults to "btn_<index>"

btn = sdk.NotificationButton("Cancel", on_cancel, id="cancel")
```

## `show_notification`

Creates or updates a notification on `rei_deferred_sessions` (`silent=True`) or `rei_custom_alerts` (`silent=False`). Returns a `NotificationHandle` for in-place edits or cancellation.

```python
# Simple silent notification
async def show_notification(
    title: str,
    body: str = "",
) -> NotificationHandle:
    note = await sdk.show_notification("Sync", "Completed.")


# Full notification with progress bar, buttons, and callbacks
async def show_notification(
    title: str,                                                                      # notification title
    body: str = "",                                                                  # main line
    *,
    sub_text: str | None = None,                                                     # header sub-text
    big_text: str | None = None,                                                     # expandable BigTextStyle body
    progress: tuple[int, int, bool] | None = None,                                   # (current, max, indeterminate)
    ongoing: bool = False,                                                           # True -> non-swipeable
    auto_cancel: bool = True,                                                        # True -> dismiss on tap
    silent: bool = True,                                                             # True -> IMPORTANCE_LOW silent channel; False -> DEFAULT alert channel
    buttons: list[NotificationButton | tuple[str, Callable[[], Any]]] | None = None, # max 3; tuple is (label, callback)
    on_tap: Callable[[], Any] | None = None,                                         # RAM-only tap callback
    on_dismiss: Callable[[], Any] | None = None,                                     # RAM-only swipe-away callback (runs even if paused)
    notif_id: NotificationHandle | int | None = None,                                # pass handle/int > 0 to update in place
) -> NotificationHandle:
    note = await sdk.show_notification(
        "Download",
        "25% complete",
        sub_text="ytdl",
        big_text="Downloading clip.mp4...",
        progress=(25, 100, False),
        ongoing=True,
        auto_cancel=False,
        silent=True,
        buttons=[
            ("Pause", lambda: sdk.toast("Paused")),
            sdk.NotificationButton("Cancel", lambda: note.cancel(), id="cancel"),
        ],
        on_tap=lambda: sdk.toast("Tapped"),
        on_dismiss=lambda: sdk.log.info("dismissed"),
    )
```

## `NotificationHandle`

Handle returned by `show_notification()` and `ctx.notify()`. Supports partial in-place edits (`_UNSET` fields keep their previous values).

```python
class NotificationHandle:
    id: int  # Android notification ID

    async def edit(
        self,
        *,
        title: str | None = _UNSET,
        body: str | None = _UNSET,
        sub_text: str | None = _UNSET,
        big_text: str | None = _UNSET,
        progress: tuple[int, int, bool] | None = _UNSET,
        ongoing: bool = _UNSET,
        auto_cancel: bool = _UNSET,
        silent: bool = _UNSET,
        buttons: list[NotificationButton | tuple[str, Callable[[], Any]]] | None = _UNSET,
        on_tap: Callable[[], Any] | None = _UNSET,
        on_dismiss: Callable[[], Any] | None = _UNSET,
    ) -> NotificationHandle:
        await note.edit(body="Done!", progress=None, ongoing=False, buttons=None)

    async def cancel(self) -> bool:
        await note.cancel()
```

## Callback Management & Host Dispatch

In-RAM callback cleanup helpers and the entry point invoked by Kotlin's `SessionActionReceiver`.

```python
def clear_callbacks(
    notif_id: int | None = None,  # None clears all notification callbacks
) -> None:
    sdk.notifications.clear_callbacks(note.id)

def clear_module_callbacks(
    module_id: str,
) -> None:
    sdk.notifications.clear_module_callbacks("my_plugin")

# Invoked by Kotlin SessionActionReceiver over the :python RPC channel
async def dispatch_callback(
    notif_id: int,
    event_kind: str,     # "tap" | "dismiss" | "button"
    action_id: str = "", # button id when event_kind == "button"
) -> str:                # JSON {"ok": bool, "called"?: bool, "code"?: str, ...}
    await sdk.notifications.dispatch_callback(note.id, "button", "cancel")
```
