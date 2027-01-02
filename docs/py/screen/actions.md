# Screen Actions, Gestures & Timing (`sdk.screen`)

Source: [`app/src/main/python/sdk/screen.py`](../../../app/src/main/python/sdk/screen.py)

Accessibility node actions, global navigation actions, touch gestures, API 30+ screenshots, and pause-aware async sleeps.

## `ACTIONS` & `GLOBAL`

`IntEnum` constants matching Android `AccessibilityNodeInfo` and `AccessibilityService` action IDs.

```python
class ACTIONS(IntEnum):
    FOCUS = 1
    CLEAR_FOCUS = 2
    SELECT = 4
    CLEAR_SELECTION = 8
    CLICK = 16
    LONG_CLICK = 32
    ACCESSIBILITY_FOCUS = 64
    CLEAR_ACCESSIBILITY_FOCUS = 128
    SCROLL_FORWARD = 4096            # allowed in adapter_mode
    SCROLL_BACKWARD = 8192           # allowed in adapter_mode
    COPY = 16384
    PASTE = 32768
    CUT = 65536
    SET_SELECTION = 131072
    EXPAND = 262144
    COLLAPSE = 524288
    DISMISS = 1048576
    SET_TEXT = 2097152

class GLOBAL(IntEnum):
    BACK = 1
    HOME = 2
    RECENTS = 3
    NOTIFICATIONS = 4
    QUICK_SETTINGS = 5
    POWER_DIALOG = 6
    TOGGLE_SPLIT_SCREEN = 7
    LOCK_SCREEN = 8
    TAKE_SCREENSHOT = 9
    DISMISS_NOTIFICATION_SHADE = 15
```

## `node_action` & `global_action`

Performs an action on a live node `ref` (in `adapter_mode`, only `SCROLL_FORWARD`/`SCROLL_BACKWARD` are permitted by Kotlin) or a system-wide global action. Blocked in read-only adapter hooks.

```python
async def node_action(
    ref: int,                           # Node.ref (> 0) from current owner's snapshot
    action_id: int,                     # sdk.ACTIONS.* int
    args: dict[str, Any] | None = None, # optional Android action Bundle args
) -> bool:
    await sdk.node_action(node.ref, sdk.ACTIONS.CLICK)
    await sdk.node_action(node.ref, sdk.ACTIONS.SET_TEXT, {"ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE": "hi"})

async def global_action(
    action_id: int,                     # sdk.GLOBAL.* int
) -> bool:
    await sdk.global_action(sdk.GLOBAL.BACK)
```

## `gesture`, `tap`, `long_press` & `swipe`

Dispatches synthetic touch gestures off the main thread. Aborted immediately if Global Pause turns ON. Blocked in read-only adapter hooks.

```python
async def gesture(
    strokes: list[list[list[float | int]]],  # list of strokes; each stroke is [[x, y], ...]
    duration_ms: int = 100,                  # stroke duration in ms
) -> bool:
    await sdk.gesture([[[100, 500], [500, 500]]], duration_ms=220)

async def tap(
    x: float,
    y: float,
    duration_ms: int = 50,
) -> bool:
    await sdk.tap(540, 1200, duration_ms=50)

async def long_press(
    x: float,
    y: float,
    duration_ms: int = 600,
) -> bool:
    await sdk.long_press(540, 1200, duration_ms=600)

async def swipe(
    x1: float,
    y1: float,
    x2: float,
    y2: float,
    duration_ms: int = 300,
) -> bool:
    await sdk.swipe(200, 1200, 800, 1200, duration_ms=250)
```

## `screenshot`

Captures the screen (API 30+; optional crop bounds) straight into RAM `MemStore` and returns its `mem_id`. Blocked in read-only adapter hooks.

```python
async def screenshot(
    bounds: Bounds | dict[str, int] | None = None,  # None = full screen; or {"left", "top", "right", "bottom"}
    quality: int = 80,                              # clamped to 30..95 in Kotlin
) -> str:                                           # MemStore mem_id
    full_id = await sdk.screenshot(quality=80)
    crop_id = await sdk.screenshot(bounds=ctx.chat.photo_bounds, quality=85)
```

## `sleep_ms` & `sleep`

Pause-aware async sleeps backed by an `asyncio.Event` (0% CPU). Immediately raise `ServicePaused` if Global Pause activates during the sleep.

```python
async def sleep_ms(
    ms: float,       # values <= 0 return immediately
) -> None:
    await sdk.sleep_ms(250)

async def sleep(
    seconds: float,  # values <= 0 return immediately
) -> None:
    await sdk.sleep(1.5)
```
