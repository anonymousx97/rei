# Host Status Checks (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/py/HostBridgeDispatcher.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridgeDispatcher.kt)

Fast boolean guardrail checks called by Python over the `:python` RPC bridge.

## `isPaused`

Returns `true` if Global Pause is active.

```kotlin
// RPC name: "isPaused"
fun isPaused(): Boolean {
    val paused = bridge.isPaused()
}
```

## `isContextChanged`

Returns `true` if `sessionId` is blank, expired, or the user navigated away from its originating chat.

```kotlin
// RPC name: "isContextChanged"
fun isContextChanged(
    sessionId: String,  // live session ID; blank -> true
): Boolean {
    val changed = bridge.isContextChanged(sessionId)
}
```

## `isPackageAllowed`

Returns `true` only when Global Pause is OFF, `packageName` is non-blank, and the package passes either the global Allowlist (`moduleId` blank) or the module's narrowed `APPS` check.

```kotlin
// RPC name: "isPackageAllowed"
fun isPackageAllowed(
    moduleId: String?,    // null/blank -> global allowlist only; else checks module APPS narrowing
    packageName: String?, // Android package name; null/blank -> false
): Boolean {
    val allowed = bridge.isPackageAllowed("hello", "com.whatsapp")
}
```
