# Plugin Overlay Host (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/service/overlay/OverlaySpecParser.kt`](../../app/src/main/java/com/anonymousx97/rei/service/overlay/OverlaySpecParser.kt)

Manages HTML-like `TYPE_APPLICATION_OVERLAY` windows (max 3 concurrent, `FLAG_NOT_FOCUSABLE`, bounded to target app pane) and `LeaseWatchdog` heartbeats (`2s` ping / `4s` timeout).

## `overlayDraw`

Parses `specJson` and renders/updates the native overlay **off the main thread** against Kotlin-resolved anchor bounds.

```kotlin
// RPC name: "overlayDraw"
fun overlayDraw(
    ownerId: String,   // command/session owner (dismissed on session finish when persist=false)
    moduleId: String?,
    specJson: String,  // required: id (<=64) + ("root" | "preset")
                       // top-level: duration_ms (0..120_000), persist (bool), touchable (bool, default true),
                       //   fallback_toast (<=200), style (NodeStyle),
                       //   anchor: {v?: "top"|"center"|"bottom", h?: "start"|"left"|"center"|"end"|"right", dx?: -400..400, dy?: -600..600, width?: "wrap"|"match"|"full"|0..1200|0.0..1.0, max_height_dp?: 48..900}
                       // presets: "pill" | "banner" | "card" | "picker_row" | "picker_grid" (+ title, body, items, buttons, columns 2..6, select_mode, spinner)
                       // node types (max 128, depth <=10): "row"|"column"|"box"|"scroll"|"grid"|"text"|"image"|"button"|"progress"|"spacer"|"divider"
                       // on_tap: "dismiss"|"__dismiss__"|"<py_cb_id>"|{"action":"dismiss"|"commit_media"|"copy_text"|"insert_text"|"toast"|"py", ...}
                       // color tokens: "#RRGGBB"|"#AARRGGBB"|"transparent"|"white"|"black"|"primary"|"on_primary"|"surface"|"surface_variant"|"card"|"sheet"|"on_surface"|"on_surface_variant"|"secondary"|"outline"
): String {            // data: true | err: paused | main_thread | action_failed
    bridge.overlayDraw(
        sessionId,
        "my_plugin",
        """{"id":"ov1","preset":"pill","body":"Working...","anchor":{"v":"top","h":"center"}}"""
    )
}
```

## `overlayDismiss`, `overlayCanDraw` & `leasePing`

Releases an overlay, checks `SYSTEM_ALERT_WINDOW`, or refreshes a `LeaseWatchdog` entry.

```kotlin
// RPC name: "overlayDismiss"
fun overlayDismiss(
    overlayId: String,
): String {            // data: Boolean (true if overlay was active)
    bridge.overlayDismiss("ov1")
}

// RPC name: "overlayCanDraw"
fun overlayCanDraw(): String {  // data: Boolean (Settings.canDrawOverlays)
    bridge.overlayCanDraw()
}

// RPC name: "leasePing" (dispatcher returns true; ignored when paused/destroyed)
fun leasePing(
    kind: String,      // "display" | "overlay"
    key: String,       // session_id or overlay_id
) {
    bridge.leasePing("overlay", "ov1")
}
```
