# RAM Media Store (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/ReiApp.kt`](../../app/src/main/java/com/anonymousx97/rei/ReiApp.kt)

CRUD and sharing methods for temporary binary media held strictly in RAM (`MemStore`, never `cacheDir`). For `memRenderCard`, see [`render.md`](render.md).

## `memInfo`, `memList` & `memDelete`

Inspects, lists, or removes entries in `MemStore`.

```kotlin
// RPC name: "memInfo"
fun memInfo(
    memId: String,
): String {        // data: {id, mime, name, size, created_at, expires_at} | err: mem_not_found
    bridge.memInfo(memId)
}

// RPC name: "memList"
fun memList(): String {  // data: [ {id, mime, name, size, created_at, expires_at}, ... ]
    bridge.memList()
}

// RPC name: "memDelete"
fun memDelete(
    memId: String,
): String {        // data: Boolean (true if entry existed)
    bridge.memDelete(memId)
}
```

## `memShareUri` & `memShareIntent`

Mints a `content://` URI with optional read-grant to an allowlisted package, or launches `ACTION_SEND` (**off the main thread**) with optional caption.

```kotlin
// RPC name: "memShareUri"
fun memShareUri(
    moduleId: String?,
    memId: String,
    targetPackage: String?, // null/blank skips grantUriPermission; else checked against allowlist
): String {                 // data: "content://..." | err: paused | mem_not_found | app_not_allowed | action_failed
    bridge.memShareUri("now", memId, "com.whatsapp")
}

// RPC name: "memShareIntent"
fun memShareIntent(
    moduleId: String?,
    memId: String,
    targetPackage: String?, // null/blank opens system chooser; else direct package + allowlist check
    caption: String?,       // optional Intent.EXTRA_TEXT
): String {                 // data: true | err: paused | main_thread | mem_not_found | app_not_allowed | action_failed
    bridge.memShareIntent("now", memId, "com.whatsapp", "Now listening...")
}
```
