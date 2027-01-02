# In-RAM Media Store (`sdk.mem`)

Source: [`app/src/main/python/sdk/media.py`](../../../app/src/main/python/sdk/media.py)

Manages temporary binary entries stored strictly in RAM (`MemStore`, never `cacheDir`) with TTL expiration and quota enforcement. For `sdk.mem.render_card()` and `sdk.mem.render_layers()`, see [`media/render.md`](render.md).

## `MemClient` (`sdk.mem`)

Singleton client for inspecting, deleting, and sharing RAM media entries.

```python
class MemClient:
    # Fetch metadata for one live MemStore entry (raises MemNotFound if missing/expired)
    async def info(
        self,
        mem_id: str,
    ) -> MemEntry:
        meta = await sdk.mem.info(mem_id)

    # List all live MemStore entries
    async def list(self) -> list[MemEntry]:
        entries = await sdk.mem.list()

    # Delete an entry from RAM immediately
    async def delete(
        self,
        mem_id: str,
    ) -> bool:
        await sdk.mem.delete(mem_id)

    # Mint a content:// URI and grant read permission to an allowlisted target package
    async def share_uri(
        self,
        mem_id: str,
        target_package: str | None = None,  # None skips URI grant; else must pass allowlist
    ) -> str:
        uri = await sdk.mem.share_uri(mem_id, target_package="com.whatsapp")

    # Launch Android ACTION_SEND with the RAM entry and optional caption
    async def share(
        self,
        mem_id: str,
        target_package: str | None = None,  # None opens system chooser; else direct target app
        caption: str | None = None,         # optional EXTRA_TEXT
    ) -> bool:
        await sdk.mem.share(mem_id, target_package=ctx.package, caption="Now playing")
```
