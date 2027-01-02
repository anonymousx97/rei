# Device Controls (`HostBridge.deviceControl`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/ReiApp.kt`](../../app/src/main/java/com/anonymousx97/rei/ReiApp.kt), [`app/src/main/java/com/anonymousx97/rei/device/DeviceController.kt`](../../app/src/main/java/com/anonymousx97/rei/device/DeviceController.kt)

Single multiplexed RPC exposing 17 Android device controls (always blocked when Global Pause is ON). Missing OS grants return `permission_denied` with `write_settings_required` or `dnd_access_required`.

## `deviceControl`

Dispatches `action` with optional string or JSON `argJson`.

```kotlin
// RPC name: "deviceControl"
// Errors: paused | permission_denied ("write_settings_required" | "dnd_access_required") | invalid_args | action_failed

// Audio volume
fun deviceControl(
    moduleId: String?,
    action: String,   // "get_volume" | "set_volume"
    argJson: String?, // get_volume: "music"|"media"|"ring"|"ringer"|"notification"|"notif"|"alarm"|"call"|"voice" (blank -> "music")
                      // set_volume: '{"stream": str, "level": int}' (clamped to 0..max; DND may block muted streams)
): String {           // get_volume data: {stream, level, max} | set_volume data: true
    bridge.deviceControl("my_plugin", "get_volume", "music")
    bridge.deviceControl("my_plugin", "set_volume", """{"stream":"music","level":8}""")
}

// Ringer & Do Not Disturb
fun deviceControl(
    moduleId: String?,
    action: String,   // "get_ringer_mode" | "set_ringer_mode" | "get_dnd" | "set_dnd"
    argJson: String?, // get_*: null
                      // set_ringer_mode: "normal" | "vibrate" | "silent" (DND Access required for "silent")
                      // set_dnd (DND Access required): "off"|"all" | "priority" | "alarms" | "none"|"total"
): String {           // get_ringer_mode: "normal"|"vibrate"|"silent" | get_dnd: "off"|"priority"|"alarms"|"none" | set_*: true
    bridge.deviceControl("my_plugin", "set_ringer_mode", "vibrate")
    bridge.deviceControl("my_plugin", "set_dnd", "priority")
}

// Display, timeout, auto-rotate & flashlight
fun deviceControl(
    moduleId: String?,
    action: String,   // "get_brightness" | "set_brightness" | "get_auto_brightness" | "set_auto_brightness" |
                      //   "get_screen_timeout" | "set_screen_timeout" | "get_auto_rotate" | "set_auto_rotate" | "set_flashlight"
    argJson: String?, // get_*: null
                      // set_brightness (WRITE_SETTINGS): "0".."255" (clamped)
                      // set_screen_timeout (WRITE_SETTINGS): "5".."3600" seconds (clamped)
                      // set_auto_brightness / set_auto_rotate (WRITE_SETTINGS) / set_flashlight: "true" | "false"
): String {           // get_brightness/timeout: Int | get_auto_*: Boolean | set_*: true
    bridge.deviceControl("my_plugin", "set_brightness", "128")
    bridge.deviceControl("my_plugin", "set_flashlight", "true")
}

// Read-only telemetry
fun deviceControl(
    moduleId: String?,
    action: String,   // "get_battery" | "get_network"
    argJson: String?, // null
): String {           // get_battery: {level, charging, plugged, temp_c}
                      // get_network: {connected, type: "wifi"|"cellular"|"ethernet"|"other"|"none"}
    bridge.deviceControl("my_plugin", "get_battery", null)
    bridge.deviceControl("my_plugin", "get_network", null)
}
```
