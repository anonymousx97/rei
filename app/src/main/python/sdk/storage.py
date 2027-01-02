from __future__ import annotations

from . import _state
from .types import StorageEntry


class StorageClient:
    async def list(self, path: str = "") -> list[StorageEntry]:
        raw = await _state.invoke("storageList", path, action="storage.list") or []
        return [StorageEntry.from_dict(item) for item in raw if isinstance(item, dict)]

    async def resolve(self, path: str) -> str:
        """Return a validated canonical absolute path for streaming large files directly from disk."""
        return str(await _state.invoke("storageResolve", path, action="storage.resolve"))

    async def read_mem(self, path: str) -> str:
        scope = _state.get_scope()
        return str(await _state.invoke("storageReadMem", scope.module_id, path, action="storage.read_mem"))

    async def write_media(self, path: str, mem_id: str) -> bool:
        return bool(await _state.invoke("storageWriteMedia", path, mem_id, action="storage.write_media"))


storage = StorageClient()
