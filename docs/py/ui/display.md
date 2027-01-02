# Display Pill & Toast

Source: [`app/src/main/python/sdk/context.py`](../../../app/src/main/python/sdk/context.py), [`app/src/main/python/sdk/media.py`](../../../app/src/main/python/sdk/media.py)

Lightweight, ephemeral status outputs: `DisplayHandle` (pane-anchored floating pill created via `ctx.display()`) and `sdk.toast()` (non-blocking fire-and-forget overlay/toast).

## `DisplayHandle`

Async context manager returned by `ctx.display(text=None)`. Inherits `LeasedHandle` (`2s` ping / `4s` timeout) and hides automatically when exiting `async with`, on Pause, or on disconnect. Falls back to one system `Toast` per command when **Display over other apps** is not granted. Text is capped at 120 chars.

```python
# Automatic lifecycle via ctx.display()
async with ctx.display(
    text: str | None = None,  # None -> "<cmd>: working..."; capped at 120 chars
) as d:                       # DisplayHandle
    await d.show("Fetching metadata...")
    await d.progress("Downloading...", 40, 100)
    await d.hide()

# Direct class API
class DisplayHandle(LeasedHandle):
    async def show(
        self,
        text: str,     # pill status label (max 120 chars)
    ) -> None:
        await d.show("Step 1/2")

    async def progress(
        self,
        text: str,     # pill label (max 120 chars)
        current: float,# current progress value
        total: float,  # total value (> 0 renders determinate bar)
    ) -> None:
        await d.progress("Uploading...", 3, 10)

    async def hide(self) -> None:
        await d.hide()
```

## `toast`

Fire-and-forget RPC (`call_nowait`) that shows a short overlay toast (max 200 chars in Kotlin). Never raises or blocks the calling task.

```python
def toast(
    message: Any,  # converted via str(message); empty strings are ignored
) -> None:
    sdk.toast("Copied to clipboard")
```
