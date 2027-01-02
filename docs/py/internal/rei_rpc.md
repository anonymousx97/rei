# Worker RPC Client (`rei_rpc.py`) *(Internal)*

Source: [`app/src/main/python/rei_rpc.py`](../../../app/src/main/python/rei_rpc.py)

Bundled-only `asyncio` abstract Unix socket RPC client (lives outside `filesDir/python/sdk/` so custom SDK edits cannot break IPC). Connects to `p1`'s `LocalServerSocket` (`\x00<socket_name>`), verifies peer UID via `SO_PEERCRED`, and uses a `16 MiB` line limit.

## `RpcBridge`

Async `HostBridge` proxy passed into `sdk.init()` inside the `:python` process.

```python
class RpcBridge:
    paused_cache: bool | None

    def set_paused_cache(self, paused: bool) -> None: ...
    def call_nowait(self, method: str, *args: Any) -> None:
        bridge.call_nowait("toast", "Hi")

    async def call_bool(
        self,
        method: str,
        *args: Any,
        default: bool = False,
    ) -> bool:
        allowed = await bridge.call_bool("isPackageAllowed", "mod", "com.whatsapp", default=False)

    async def call(
        self,
        method: str,
        *args: Any,
        timeout_s: float = 120.0,
    ) -> str:                              # JSON {"ok", "data" | "code", "reason"}
        raw = await bridge.call("memList", timeout_s=30.0)

    async def is_paused(self) -> bool: ...
    async def is_context_changed(self, session_id: str) -> bool: ...
    async def is_package_allowed(self, module_id: str | None, package_name: str | None) -> bool: ...

    # Fire-and-forget convenience wrappers
    def clearRefs(self, owner_id: str) -> None: ...
    def toast(self, message: str) -> None: ...
    def logRecord(
        self,
        tag: str,
        level: str,
        message: str,
        verbose: bool,
        trace: str | None = None,
    ) -> None: ...
```

## `serve` & `stop`

Entry points invoked by Kotlin's `PythonWorkerService` on a dedicated daemon thread (`ReiPyLoop`).

```python
def serve(
    socket_name: str,      # abstract Unix socket name (without leading "\x00")
    host: Any,             # PythonHost instance providing bootstrapSdkForRpc, reloadSdkForRpc, etc.
    expected_uid: int = -1,# expected SO_PEERCRED UID (>= 0 enforced)
) -> None:                 # blocks until socket closes or stop() is called
    rei_rpc.serve(socket_name, host, my_uid)

def stop() -> None:        # thread-safe shutdown signal for the active asyncio loop
    rei_rpc.stop()
```
