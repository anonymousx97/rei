# Plugin Overlays (`sdk.overlay`)

Source: [`app/src/main/python/sdk/overlay.py`](../../../app/src/main/python/sdk/overlay.py), [`app/src/main/java/com/anonymousx97/rei/service/overlay/OverlaySpecParser.kt`](../../../app/src/main/java/com/anonymousx97/rei/service/overlay/OverlaySpecParser.kt), [`app/src/main/java/com/anonymousx97/rei/service/overlay/OverlayNodeBuilder.kt`](../../../app/src/main/java/com/anonymousx97/rei/service/overlay/OverlayNodeBuilder.kt)

Draws HTML-like native `TYPE_APPLICATION_OVERLAY` UI bounded to the active target app pane (`FLAG_NOT_FOCUSABLE`, max 3 concurrent overlays, requires **Settings → Display over other apps**; never falls back to `TYPE_ACCESSIBILITY_OVERLAY`). Also accessible via `ctx.overlay`.

## `draw`

Creates or updates an overlay from a preset (`pill`, `banner`, `card`, `picker_row`, `picker_grid`) or custom `root` node tree. Returns an `OverlayHandle` supporting `async with` for automatic lease cleanup.

```python
# Preset horizontal picker with native tap action and lease cleanup
async with await sdk.overlay.draw(
    id: str | None = None,                        # max 64 chars; default "ov_<10-hex>"
    preset: str | None = None,                    # "pill" | "banner" | "card" | "picker_row" | "picker_grid"
    duration_ms: int = 0,                         # 0 (until dismissed/pause) | 1..120_000 ms
    persist: bool = False,                        # False -> LeasedHandle (2s ping / 4s timeout); True -> no lease
    touchable: bool = True,                       # False -> pass all touches through
    anchor: dict[str, Any] | None = None,         # v: "top"|"center"|"bottom"; h: "start"|"left"|"center"|"end"|"right"; dx: -400..400; dy: -600..600; width: "wrap"|"match"|"full"|0..1200|0.0..1.0; max_height_dp: 48..900
    title: str | None = None,                     # max 120 chars
    items: list[dict[str, Any]] | None = None,    # node dicts (max 128 total nodes, depth <= 10); images <= 768px
    buttons: list[dict[str, Any]] | None = None,  # button node dicts; on_tap: callable | OverlayAction.* | "dismiss"
    select_mode: str | None = None,               # "none" | "single" | "multi"
) as ov:                                          # OverlayHandle
    ov = await ctx.overlay.draw(
        id="gif_picker",
        preset="picker_row",
        title="GIFs",
        anchor={"v": "bottom", "h": "center", "width": 0.95},
        select_mode="single",
        items=[
            {
                "type": "image",
                "id": "g1",
                "mem_id": mem_id,
                "width": 96,
                "height": 96,
                "scale": "crop",                  # "crop" | "fit"
                "selectable": True,
                "on_tap": sdk.OverlayAction.commit_media(mem_id, mime_type="image/gif", dismiss=True),
            }
        ],
        buttons=[{"type": "button", "id": "close", "text": "Close", "on_tap": sdk.OverlayAction.dismiss()}],
    )
    ev = await ov.wait(timeout=30.0)


# Custom node tree (root) with Python callback and card styling
async def draw(
    spec: dict[str, Any] | None = None,           # base overlay dict; explicit kwargs override keys
    *,
    root: dict[str, Any] | None = None,           # type: "row"|"column"|"box"|"scroll"|"grid"|"text"|"image"|"button"|"progress"|"spacer"|"divider"
    style: dict[str, Any] | None = None,          # bg, radius (n|[tl,tr,br,bl]), border_color, border_width (0..8), padding/margin (n|[h,v]|[l,t,r,b]), width, height, weight (0..10), alpha (0..1), selected_bg, selected_border_color
    body: str | None = None,                      # preset body text (max 2000 chars)
    columns: int | None = None,                   # grid/picker_grid columns: 2..6 (default 3)
    fallback_toast: str | None = None,            # max 200 chars; shown if overlay permission missing
    on_dismiss: Callable[..., Any] | None = None, # () or (event_dict)
) -> OverlayHandle:
    ov = await sdk.overlay.draw(
        root={
            "type": "row",
            "gap": 8,                             # 0..64 dp
            "align": "center",                    # "start" | "center" | "end" | "bottom"
            "justify": "start",                   # "start" | "center" | "end" | "right"
            "children": [
                {"type": "text", "text": "Ready", "size": 14, "bold": True, "italic": False, "max_lines": 1, "color": "on_surface"},
                {"type": "progress", "current": 1, "total": 2, "progress_color": "primary", "track_color": "#40FFFFFF"},
                {"type": "button", "id": "go", "text": "Run", "style": "filled", "disabled": False, "on_tap": lambda ev: sdk.toast(ev["node_id"])},
            ],
        },
        style={"bg": "card", "radius": 16, "padding": [12, 8], "border_color": "outline", "border_width": 1},
        fallback_toast="Grant Display over other apps",
        on_dismiss=lambda: sdk.log.info("overlay closed"),
    )
# Color tokens: #RRGGBB | #AARRGGBB | transparent | white | black | primary | on_primary |
#   surface | surface_variant | card | sheet | on_surface | on_surface_variant | secondary | outline
# Button style: "tonal" (default) | "filled" | "outlined" | "text"
# Scroll axis: "vertical" (default) | "horizontal"
```

## `OverlayAction`

Builders for direct Kotlin-side `on_tap` actions that execute with zero Python round-trip.

```python
class OverlayAction:
    @staticmethod
    def dismiss() -> dict[str, Any]:
        return OverlayAction.dismiss()

    @staticmethod
    def commit_media(
        mem_id: str,                    # MemStore entry ID
        mime_type: str = "image/gif",   # e.g. "image/gif" | "image/webp.wasticker"
        description: str | None = None,
        *,
        dismiss: bool = True,           # True -> dismiss overlay after commit
    ) -> dict[str, Any]:
        action = OverlayAction.commit_media(mem_id, mime_type="image/webp.wasticker", dismiss=True)

    @staticmethod
    def copy_text(
        text: str,                      # max 2000 chars
        *,
        dismiss: bool = False,
    ) -> dict[str, Any]:
        action = OverlayAction.copy_text("copied!", dismiss=False)

    @staticmethod
    def insert_text(
        text: str,                      # max 2000 chars
        *,
        dismiss: bool = True,
    ) -> dict[str, Any]:
        action = OverlayAction.insert_text("inserted!", dismiss=True)

    @staticmethod
    def toast(
        text: str,                      # max 200 chars
    ) -> dict[str, Any]:
        action = OverlayAction.toast("Done")
```

## `OverlayHandle`

Async handle returned by `sdk.overlay.draw()`. Inherits `LeasedHandle` (pings Kotlin every 2s when `persist=False`, auto-dismissing on exit or lease expiry).

```python
class OverlayHandle(LeasedHandle):
    id: str

    async def update(
        self,
        spec: dict[str, Any] | None = None,  # replaces overlay with same self.id
        **kwargs: Any,                       # any draw() keyword argument
    ) -> OverlayHandle:
        await ov.update(preset="pill", body="Still working...")

    async def wait(
        self,
        timeout: float | None = None,        # seconds; None waits until tap/dismiss/pause (raises ServicePaused on pause)
    ) -> dict[str, Any] | None:              # {"overlay_id", "event", "node_id", "selected_ids"} | None on timeout
        ev = await ov.wait(timeout=15.0)

    async def dismiss(self) -> bool:
        await ov.dismiss()

    async def __aenter__(self) -> Self: ...
    async def __aexit__(self, *_exc: object) -> None: ...  # stops lease and dismisses overlay
```

## `can_draw` & `dismiss`

Permission check and standalone dismissal by overlay ID.

```python
async def can_draw() -> bool:  # True if SYSTEM_ALERT_WINDOW is granted
    if not await sdk.overlay.can_draw():
        sdk.toast("Enable Display over other apps")

async def dismiss(
    overlay_id: str,  # ID passed to or generated by draw()
) -> bool:
    await sdk.overlay.dismiss("gif_picker")
```

## Callback Management & Host Dispatch

Internal helpers managing the in-RAM Python callback map and incoming Kotlin RPC events.

```python
def clear_callbacks(
    overlay_id: str | None = None,  # None clears all overlays
) -> None:
    sdk.overlay.clear_callbacks("gif_picker")

def clear_owner_callbacks(owner_id: str) -> None:
    sdk.overlay.clear_owner_callbacks(ctx.id)

def clear_module_callbacks(module_id: str) -> None:
    sdk.overlay.clear_module_callbacks("my_plugin")

# Invoked by Kotlin PluginOverlayHost over the :python RPC channel
async def dispatch_callback(
    overlay_id: str,
    event_kind: str,              # "tap" | "dismiss"
    node_id: str = "",            # tapped node/action id
    selected_ids_json: str = "[]",# JSON array of selected node ids
) -> str:                         # JSON {"ok": bool, "called"?: bool, "code"?: str, ...}
    await sdk.overlay.dispatch_callback("gif_picker", "tap", "g1", '["g1"]')
```
