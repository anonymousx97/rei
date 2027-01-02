# Card & Layer Renderer (`HostBridge.memRenderCard`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/service/CardRenderer.kt`](../../app/src/main/java/com/anonymousx97/rei/service/CardRenderer.kt), [`app/src/main/java/com/anonymousx97/rei/service/CardLayerRenderer.kt`](../../app/src/main/java/com/anonymousx97/rei/service/CardLayerRenderer.kt)

Renders either a preset card (`CardRenderer`) or a multi-layer Canvas spec (`CardLayerRenderer`, when `"layers"` is present) **off the main thread** into RAM `MemStore`.

## `memRenderCard`

Accepts a JSON spec and returns `{"ok": true, "data": {"mem_id", "width", "height", "size"}}`.

```kotlin
// RPC name: "memRenderCard"
// Errors: paused | main_thread | invalid_args | quota_exceeded | action_failed

// Preset mode (no "layers" key)
fun memRenderCard(
    moduleId: String?,
    specJson: String,  // required: title (<=160)
                       // optional: subtitle (<=160), meta (<=120), badge (<=32), time_left/time_right (<=16),
                       //   progress (>=0), total (>0), art_mem_id, icon_mem_id, fallback_glyph (<=2),
                       //   format ("jpeg"|"png"|"webp", default "jpeg"), quality (30..95, default 85),
                       //   fit_square (0=1080x380 wide | 64..1024 square), max_bytes (auto steps lossy q down by 10 to min 30),
                       //   display_name (<=64), mime_type (<=128)
): String {
    bridge.memRenderCard("now", """{"title":"Track","subtitle":"Artist","format":"webp","fit_square":512,"max_bytes":95000}""")
}

// Multi-layer mode ("layers" array present, max 32 layers)
fun memRenderCard(
    moduleId: String?,
    specJson: String,  // width/height (64..1536, default 512), radius, bg, stroke, stroke_w (>=1, default 2),
                       //   dominant_from (MemStore ID), format (default "webp"), quality (30..95, default 85),
                       //   max_bytes, display_name, mime_type
                       // layer types:
                       //   "image":    {mem_id, x, y, w, h, radius?, alpha? (0..1), blur?, scale?: "cover"|"contain"}
                       //   "gradient": {x?, y?, w?, h?, direction?: "bottom"|"top"|"left"|"right"|"radial", colors: [...>=2], stops?, radius_px?, radius?}
                       //   "rect":     {x, y, w, h, radius?, color?, stroke?, stroke_w?}
                       //   "text":     {text (<=300), x, y, max_w (>=20), size (8..160), bold?, max_lines (1..6), align?: "left"|"center"|"right", anchor?: "top"|"bottom", line_mult?, color?}
                       //   "pill":     {text (<=32), x | right, y, size (8..64), h_pad?, v_pad?, bold?, bg?, color?}
                       //   "progress": {x, y, w, h, value, total (>0), bg?, fg?}
                       // colors: "#RRGGBB" | "#AARRGGBB" | "dominant" | "dominant_dark" | "dominant:AA" | "dominant_dark:AA"
): String {
    bridge.memRenderCard(
        "now",
        """{"width":512,"height":512,"radius":56,"bg":"dominant_dark","dominant_from":"m1","format":"webp","max_bytes":95000,"layers":[{"type":"text","text":"Hi","x":32,"y":480,"anchor":"bottom","size":36,"bold":true}]}"""
    )
}
```
