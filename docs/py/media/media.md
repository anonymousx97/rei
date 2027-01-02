# Now Playing, Media IME & Clipboard

Source: [`app/src/main/python/sdk/media.py`](../../../app/src/main/python/sdk/media.py), [`app/src/main/java/com/anonymousx97/rei/service/MediaNotificationListener.kt`](../../../app/src/main/java/com/anonymousx97/rei/service/MediaNotificationListener.kt), [`app/src/main/java/com/anonymousx97/rei/service/ime/Sticker.kt`](../../../app/src/main/java/com/anonymousx97/rei/service/ime/Sticker.kt)

On-demand `MediaSession` reading, headless `InputConnectionCompat.commitContent()` sticker/media insertion, and host clipboard helpers.

## `now_playing`

Queries active `MediaSession` metadata on demand (with `MediaStyle`/`CATEGORY_TRANSPORT` fallback). Requires **Settings → Notification Access** (raises `PermissionDenied` with `notification_access_required` otherwise). Returns `None` when nothing is playing.

```python
async def now_playing(
    include_art: bool = False,  # True -> stores album art (JPEG) and app icon (PNG) in MemStore
) -> dict[str, Any] | None:     # {title, artist, album, package, app_name, state, position_ms, duration_ms, [art_mem_id, icon_mem_id]}
    info = await sdk.now_playing(include_art=True)
    # state: "playing" | "paused" | "buffering" | "stopped" | "unknown"
```

## `commit_media`

Temporarily swaps to headless `MediaImeService` (API 30+, **Settings → Media Keyboard**), commits a `MemStore` URI via `InputConnectionCompat.commitContent()`, and reverts strictly to the previous active IME. Serialized FIFO with dialogs via `promptImeMutex`.

```python
async def commit_media(
    mem_id: str,                                # live MemStore handle
    mime_type: str = "image/webp.wasticker",    # max 128 chars; e.g. "image/webp.wasticker" | "image/gif" | "image/jpeg"
    target_package: str | None = None,          # None skips package check; else must match editor & allowlist
    description: str = "media",                 # ClipDescription label (max 80 chars)
) -> dict[str, Any]:                            # {"committed": True, "accepted_mimes": list[str]}
    res = await sdk.commit_media(
        card["mem_id"],
        mime_type="image/webp.wasticker",
        target_package=ctx.package,
        description="Now Playing",
    )
# Note: WhatsApp expects 512x512 WebP under 100 KB for "image/webp.wasticker" (pass max_bytes=95_000 when rendering).
```

## `ClipboardClient` (`sdk.clipboard`)

Singleton client for writing to the system clipboard and reading the host's last tracked copy.

```python
class ClipboardClient:
    # Write text to the Android clipboard (gated by Global Pause)
    async def set(
        self,
        text: str,
    ) -> bool:
        await sdk.clipboard.set("hello world")

    # Return the last text copied/tracked by the host (None when paused or empty)
    async def last(self) -> str | None:
        previous = await sdk.clipboard.last()
```
