# Confined External Storage (`sdk.storage`)

Source: [`app/src/main/python/sdk/storage.py`](../../../app/src/main/python/sdk/storage.py), [`app/src/main/java/com/anonymousx97/rei/storage/ConfinedStorage.kt`](../../../app/src/main/java/com/anonymousx97/rei/storage/ConfinedStorage.kt)

Path-confined shared external storage client requiring **Settings → Storage Access** (`MANAGE_EXTERNAL_STORAGE` on API 30+, `READ_EXTERNAL_STORAGE` below). Always blocks `..`, backslashes, control chars, `Android/data`, `Android/obb`, and app-private dirs (`filesDir`, `cacheDir`, `codeCacheDir`, `noBackupFilesDir`, `externalCacheDir`, `getExternalFilesDir`).

## `StorageClient` (`sdk.storage`)

Singleton client for listing folders, resolving canonical paths for large streaming I/O, reading small files into RAM, and writing media files with `MediaScannerConnection.scanFile()`.

```python
class StorageClient:
    # List up to 200 entries (sorted dirs first) relative to shared external storage root
    async def list(
        self,
        path: str = "",  # "" = external storage root; e.g. "Download"
    ) -> list[StorageEntry]:
        entries = await sdk.storage.list("Download")

    # Validate & return canonical absolute path for direct disk I/O (ideal for files > 16 MB)
    # Path MUST already exist: resolve the parent folder, then join the filename in Python.
    async def resolve(
        self,
        path: str,       # existing confined relative or absolute path
    ) -> str:            # raises StoragePermissionError | PathDenied | ActionFailed ("file not found")
        out_dir = await sdk.storage.resolve("Download")
        target = os.path.join(out_dir, "video.mp4")

    # Read a bounded file straight into RAM MemStore (respects MemStore & module/global RAM limits)
    async def read_mem(
        self,
        path: str,       # existing confined file path
    ) -> str:            # returns MemStore mem_id; raises QuotaExceeded if over limit
        mem_id = await sdk.storage.read_mem("Pictures/sample.jpg")

    # Write a MemStore entry to a writable shared media folder (creates missing subfolders + media-scans)
    # Allowed prefixes: Android/media/, DCIM/, Pictures/, Movies/, Music/, Download/, Documents/
    async def write_media(
        self,
        path: str,       # destination path under an allowed media folder
        mem_id: str,     # live MemStore handle
    ) -> bool:
        await sdk.storage.write_media("Download/clip.mp4", mem_id)
```
