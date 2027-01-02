# Screen, Nodes, Gestures & Screenshots (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/py/SnapshotEncoder.kt`](../../app/src/main/java/com/anonymousx97/rei/py/SnapshotEncoder.kt)

Accessibility tree capture (with `isPassword` redaction and no `ref`), owner-scoped node actions, global actions, touch gestures, API 30+ screenshots, and RAM screen dumps. All JSON-returning methods return `{"ok": true, "data": ...}` or `{"ok": false, "code": "...", "reason": "..."}`.

## `snapshot`

Captures the active window into `ownerId`'s ref bucket. Fails with `paused`, `app_not_allowed`, or `window_unavailable`.

```kotlin
// RPC name: "snapshot"
fun snapshot(
    ownerId: String,          // ref-bucket owner (blank -> ScreenBridge.DEFAULT_OWNER_ID)
    moduleId: String?,        // module ID for allowlist check; null ok
    expectedPackage: String?, // if non-blank, fails when foreground window differs
    raw: Boolean,             // true -> include hidden/unlabeled nodes
    tree: Boolean,            // true -> nested "root" with "children"; false -> flat "nodes"
    maxNodes: Int,            // coerced to 1..ScreenBridge.MAX_ALLOWED_NODES (1500)
    maxDepth: Int,            // coerced to 1..ScreenBridge.MAX_ALLOWED_DEPTH
    includeRef: Boolean,      // true -> emit "ref" (and "parent" in flat mode)
): String {                   // data: {truncated, count, [package], nodes | root}
    bridge.snapshot(sessionId, "hello", "com.whatsapp", false, false, 600, 40, true)
}
```

## `nodeAction`

Invokes an `AccessibilityNodeInfo` action on `ref` inside `ownerId`'s bucket. When `adapterMode = true`, only `4096` (`SCROLL_FORWARD`) and `8192` (`SCROLL_BACKWARD`) are permitted.

```kotlin
// RPC name: "nodeAction"
fun nodeAction(
    ownerId: String,      // ref-bucket owner
    moduleId: String?,
    ref: Int,             // > 0 (else "invalid_args")
    actionId: Int,        // AccessibilityNodeInfo action int (adapterMode allows 4096 | 8192 only)
    argsJson: String?,    // optional JSON object of Bundle args; null ok
    adapterMode: Boolean, // true -> scroll-only security gate
): String {               // data: true | err: paused | invalid_args | app_not_allowed | action_failed
    bridge.nodeAction(sessionId, "hello", 12, 16, null, false)
}
```

## `clearRefs`

Releases node refs held in `ScreenBridge` for `ownerId` (or clears all buckets when blank).

```kotlin
// RPC name: "clearRefs" (dispatcher returns true)
fun clearRefs(
    ownerId: String,  // blank clears every bucket
) {
    bridge.clearRefs(sessionId)
}
```

## `globalAction`

Performs an `AccessibilityService.performGlobalAction(actionId)` call (e.g. `BACK=1`, `HOME=2`, `RECENTS=3`, `DISMISS_NOTIFICATION_SHADE=15`).

```kotlin
// RPC name: "globalAction"
fun globalAction(
    moduleId: String?,
    actionId: Int,     // AccessibilityService.GLOBAL_ACTION_*
): String {            // data: true | err: paused | action_failed
    bridge.globalAction("hello", 1)
}
```

## `gesture`

Dispatches synthetic touch strokes **off the main thread**, aborting immediately if Global Pause turns ON.

```kotlin
// RPC name: "gesture"
fun gesture(
    moduleId: String?,
    strokesJson: String, // JSON array of strokes: [[[x, y], ...], ...]
    durationMs: Long,    // stroke duration in ms
): String {              // data: true | err: paused | main_thread | invalid_args | action_failed
    bridge.gesture("hello", "[[[100,500],[500,500]]]", 220L)
}
```

## `screenshot`

Captures the screen (API 30+; optional crop bounds) **off the main thread** into RAM `MemStore`.

```kotlin
// RPC name: "screenshot"
fun screenshot(
    moduleId: String?,
    boundsJson: String?, // null = full screen; or '{"left":int,"top":int,"right":int,"bottom":int}' (right>left, bottom>top)
    quality: Int,        // coerced to 30..95
): String {              // data: {mem_id, width, height, size} | err: paused | main_thread | invalid_args | app_not_allowed | quota_exceeded | screenshot_error
    bridge.screenshot("hello", null, 80)
}
```

## `dumpScreen`

Captures the current screen into `DumpBuffer` (RAM) and returns its node count.

```kotlin
// RPC name: "dumpScreen"
fun dumpScreen(
    moduleId: String?,
    ownerId: String?,  // blank/null -> ScreenBridge.DEFAULT_OWNER_ID
): String {            // data: count (Int) | err: paused | window_unavailable
    bridge.dumpScreen("dump", sessionId)
}
```
