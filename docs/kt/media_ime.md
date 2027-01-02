# Now Playing, Media IME & Clipboard (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/service/MediaNotificationListener.kt`](../../app/src/main/java/com/anonymousx97/rei/service/MediaNotificationListener.kt), [`app/src/main/java/com/anonymousx97/rei/service/ime/Sticker.kt`](../../app/src/main/java/com/anonymousx97/rei/service/ime/Sticker.kt)

On-demand media metadata reading, headless `MediaImeService` `commitContent()` swaps (with `*Suspend` fast-path serialized on `promptImeMutex`), and clipboard read/write.

## `nowPlaying`

Reads active `MediaSession` metadata **off the main thread** (with `MediaStyle`/`CATEGORY_TRANSPORT` fallback). Requires Notification Access.

```kotlin
// RPC name: "nowPlaying"
fun nowPlaying(
    moduleId: String?,   // used to tag stored art/icon MemStore entries
    includeArt: Boolean, // true -> adds art_mem_id (JPEG) and icon_mem_id (PNG)
): String {              // data: {title, artist, album, package, app_name, state, position_ms, duration_ms, [art_mem_id, icon_mem_id]} | null
                         // err: paused | main_thread | permission_denied ("notification_access_required") | action_failed
    bridge.nowPlaying("now", true)
}
```

## `imeCommitMedia` / `imeCommitMediaSuspend`

Swaps to headless `MediaImeService` (API 30+), commits a `MemStore` URI via `InputConnectionCompat.commitContent()`, and reverts strictly to the previous IME. Runs **off the main thread**; `HostBridgeDispatcher.dispatchSuspend` routes to the suspend variant so prompts and IME commits serialize FIFO under `promptImeMutex`.

```kotlin
// RPC name: "imeCommitMedia"
fun imeCommitMedia(
    moduleId: String?,
    memId: String,          // valid live MemStore entry ID
    mimeType: String,       // non-empty, max 128 chars (e.g. "image/webp.wasticker")
    targetPackage: String?, // optional allowlist + editor.packageName check
    description: String?,   // ClipDescription label (max 80 chars, default "media")
): String {                 // ok: data {committed: true, accepted_mimes: [...]}
                            // err: paused | main_thread | invalid_args | mem_not_found | permission_denied | app_not_allowed | password_field | action_failed (+ accepted_mimes)
    bridge.imeCommitMedia("now", memId, "image/webp.wasticker", "com.whatsapp", "Now Playing")
}

internal suspend fun imeCommitMediaSuspend(
    moduleId: String?,
    memId: String,
    mimeType: String,
    targetPackage: String?,
    description: String?,
): String {
    bridge.imeCommitMediaSuspend("now", memId, "image/gif", "com.whatsapp", "GIF")
}
```

## `clipboardSet` / `clipboardSetSuspend` & `clipboardLast`

Sets clipboard text (**off the main thread**, suspend fast-path in `dispatchSuspend`) or returns the host's last tracked copied text (`null` when Global Pause is ON).

```kotlin
// RPC name: "clipboardSet"
fun clipboardSet(
    moduleId: String?,
    sessionId: String?,
    text: String,
): String {  // data: true | err: paused | main_thread | action_failed
    bridge.clipboardSet("copy", sessionId, "copied text")
}

internal suspend fun clipboardSetSuspend(
    moduleId: String?,
    sessionId: String?,
    text: String,
): String {
    bridge.clipboardSetSuspend("copy", sessionId, "copied text")
}

// RPC name: "clipboardLast"
fun clipboardLast(): String {  // data: String | null (always null while paused)
    bridge.clipboardLast()
}
```
