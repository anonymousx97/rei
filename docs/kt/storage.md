# Confined Storage (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/storage/ConfinedStorage.kt`](../../app/src/main/java/com/anonymousx97/rei/storage/ConfinedStorage.kt)

Shared external storage RPCs gated by Global Pause and OS storage permission (`MANAGE_EXTERNAL_STORAGE` on API 30+, `READ_EXTERNAL_STORAGE` below). Blocks `..`, backslashes, control chars, `Android/data`, `Android/obb`, and app-private directories.

## `storageList`

Lists up to 200 entries (dirs first, sorted case-insensitively) inside a confined folder.

```kotlin
// RPC name: "storageList"
fun storageList(
    path: String, // "" = external storage root; relative or confined absolute path
): String {       // data: [ {name, path, dir, size, mtime}, ... ]
                  // err: paused | storage_permission | path_denied | action_failed
    bridge.storageList("Download")
}
```

## `storageResolve`

Returns a canonical absolute path for an **existing** confined file/folder so Python can stream files > 16 MB straight from disk.

```kotlin
// RPC name: "storageResolve"
fun storageResolve(
    path: String, // must already exist
): String {       // data: "/storage/emulated/0/Download"
                  // err: paused | storage_permission | path_denied | action_failed ("file not found")
    bridge.storageResolve("Download")
}
```

## `storageReadMem`

Streams a bounded file directly into RAM `MemStore` respecting `MemStore.MAX_ITEM_BYTES`, global RAM limit, and module RAM limit.

```kotlin
// RPC name: "storageReadMem"
fun storageReadMem(
    moduleId: String?, // used for RAM quota accounting & entry ownership
    path: String,      // existing confined file path
): String {            // data: memId (String)
                       // err: paused | storage_permission | path_denied | quota_exceeded | action_failed
    bridge.storageReadMem("my_plugin", "Pictures/sample.jpg")
}
```

## `storageWriteMedia`

Writes a `MemStore` entry to an allowed shared media folder (`Android/media/`, `DCIM/`, `Pictures/`, `Movies/`, `Music/`, `Download/`, `Documents/`), creating parent folders if needed and invoking `MediaScannerConnection.scanFile()`.

```kotlin
// RPC name: "storageWriteMedia"
fun storageWriteMedia(
    path: String,  // destination inside writable media prefix
    memId: String, // live MemStore handle
): String {        // data: true
                   // err: paused | storage_permission | path_denied | mem_not_found | action_failed
    bridge.storageWriteMedia("Download/clip.mp4", memId)
}
```
