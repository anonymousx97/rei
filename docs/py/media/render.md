# Card & Layer Rendering (`sdk.mem.render_*`)

Source: [`app/src/main/python/sdk/media.py`](../../../app/src/main/python/sdk/media.py), [`app/src/main/java/com/anonymousx97/rei/service/CardRenderer.kt`](../../../app/src/main/java/com/anonymousx97/rei/service/CardRenderer.kt), [`app/src/main/java/com/anonymousx97/rei/service/CardLayerRenderer.kt`](../../../app/src/main/java/com/anonymousx97/rei/service/CardLayerRenderer.kt)

Zero-dependency Kotlin `Canvas` renderers storing output JPEG/PNG/WebP images directly in RAM `MemStore`. Returns `{"mem_id": str, "width": int, "height": int, "size": int}`.

## `mem.render_card`

Renders a preset wide (`1080×380`) or square (`fit_square×fit_square`) card with blurred art backdrop, badge, metadata, title, subtitle, and optional progress bar.

```python
async def render_card(
    self,
    title: str,                        # required, non-empty, max 160 chars
    subtitle: str = "",                # max 160 chars
    *,
    meta: str | None = None,           # top-left meta label (max 120 chars)
    badge: str | None = None,          # top-right pill (max 32 chars)
    progress: float | None = None,     # current progress (>= 0 with total > 0)
    total: float | None = None,        # progress denominator
    time_left: str | None = None,      # left time label (max 16 chars)
    time_right: str | None = None,     # right time label (max 16 chars)
    art_mem_id: str | None = None,     # MemStore handle for cover art & backdrop
    icon_mem_id: str | None = None,    # MemStore handle for small app icon
    fallback_glyph: str | None = None, # max 2 chars shown when art_mem_id absent
    quality: int = 85,                 # clamped to 30..95 (ignored for PNG)
    display_name: str | None = None,   # max 64 chars; default "card.{jpg|png|webp}"
    format: str = "jpeg",              # "jpeg" | "png" | "webp"
    fit_square: int = 0,               # 0 -> 1080x380 wide; 64..1024 -> square (e.g. 512)
    mime_type: str | None = None,      # max 128 chars; e.g. "image/webp.wasticker"
    max_bytes: int = 0,                # > 0 auto-steps lossy quality down by 10 until <= max_bytes (min q=30)
) -> dict[str, Any]:                   # {"mem_id", "width", "height", "size"}
    card = await sdk.mem.render_card(
        "Track Title",
        "Artist Name",
        meta="Spotify",
        badge="Playing",
        progress=65,
        total=180,
        time_left="1:05",
        time_right="3:00",
        art_mem_id=art_id,
        format="webp",
        fit_square=512,
        mime_type="image/webp.wasticker",
        max_bytes=95_000,
    )
```

## `mem.render_layers`

Renders up to 32 custom `Canvas` layers (`image`, `gradient`, `rect`, `text`, `pill`, `progress`) defined purely in Python. Supports `#RRGGBB` / `#AARRGGBB` plus `"dominant"`, `"dominant_dark"`, `"dominant:AA"`, and `"dominant_dark:AA"` sampled from `dominant_from`.

```python
async def render_layers(
    self,
    layers: list[dict[str, Any]],     # max 32 layer dicts (schemas below)
    *,
    width: int = 512,                 # clamped to 64..1536 px
    height: int = 512,                # clamped to 64..1536 px
    radius: float = 0,                # outer corner clip radius (0..min(w,h)/2)
    bg: str | None = None,            # background color token/hex
    stroke: str | None = None,        # optional outer border color
    stroke_w: float = 2.0,            # border width >= 1 px
    dominant_from: str | None = None, # MemStore image ID used for dominant / dominant_dark
    format: str = "webp",             # "webp" | "jpeg" | "png"
    quality: int = 80,                # clamped to 30..95
    display_name: str | None = None,  # max 64 chars
    mime_type: str | None = None,     # e.g. "image/webp.wasticker"
    max_bytes: int = 0,               # > 0 steps lossy quality down to fit (min q=30)
) -> dict[str, Any]:                  # {"mem_id", "width", "height", "size"}
    card = await sdk.mem.render_layers(
        [
            {"type": "image", "mem_id": art_id, "x": 0, "y": 0, "w": 512, "h": 512, "scale": "cover", "radius": 0, "alpha": 1.0, "blur": False},
            {"type": "gradient", "direction": "radial", "colors": ["dominant_dark:18", "dominant_dark:C8"], "stops": [0.25, 1.0], "radius_px": 370},
            {"type": "gradient", "direction": "bottom", "colors": ["dominant_dark:00", "dominant_dark:EB"], "stops": [0.25, 1.0]},
            {"type": "rect", "x": 24, "y": 24, "w": 464, "h": 464, "radius": 24, "color": "", "stroke": "#33FFFFFF", "stroke_w": 1.5},
            {"type": "pill", "text": "Playing", "right": 480, "y": 29, "size": 17, "h_pad": 13, "v_pad": 6, "bg": "dominant_dark:99", "color": "#FFFFFF", "bold": True},
            {"type": "progress", "x": 32, "y": 442, "w": 448, "h": 8, "value": 65, "total": 180, "bg": "#48FFFFFF", "fg": "#FFFFFF"},
            {"type": "text", "text": "Track Title", "x": 32, "y": 424, "max_w": 448, "size": 36, "bold": True, "align": "left", "anchor": "bottom", "max_lines": 2, "line_mult": 1.08, "color": "#FFFFFF"},
        ],
        width=512,
        height=512,
        radius=56,
        bg="dominant_dark",
        dominant_from=art_id,
        format="webp",
        quality=75,
        display_name="now_playing.webp",
        mime_type="image/webp.wasticker",
        max_bytes=95_000,
    )
# Layer options:
#   gradient.direction: "bottom" (default) | "top" | "left" | "right" | "radial"
#   image.scale:        "cover" (default) | "contain"
#   text.align:         "left" (default) | "center" | "right"
#   text.anchor:        "top" (default) | "bottom" (y is bottom baseline edge)
#   text:               max 300 chars, size 8..160, max_lines 1..6
#   pill:               max 32 chars, x or right, size 8..64
```
