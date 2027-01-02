# Runtime State (`sdk._state`) *(Internal)*

Source: [`app/src/main/python/sdk/_state.py`](../../../app/src/main/python/sdk/_state.py)

Holds the active `HostBridge`/`RpcBridge`, `ContextVar[CallScope]`, `asyncio.Event` pause signal, unified async `invoke()` path, and `LeasedHandle` base class.

## `CallScope`

Immutable per-invocation scope controlling `owner_id` ref buckets, `module_id`, and adapter permission flags.

```python
@dataclass(frozen=True)
class CallScope:
    owner_id: str = "default"
    module_id: str | None = None
    session_id: str | None = None
    cmd: str = ""
    chat: Any = None
    expected_package: str | None = None
    adapter_mode: bool = False  # True -> restricts node_action to scroll only
    read_only: bool = False     # True -> blocks node_action, global_action, gesture, screenshot
```

## `LeasedHandle`

Shared async base class for `DisplayHandle` and `OverlayHandle`. Periodically fires `leasePing(kind, key)` every `2.0s` while active so Kotlin auto-cleans leaked overlays if a command hangs or disconnects.

```python
class LeasedHandle:
    def __init__(
        self,
        lease_kind: str,                       # "display" | "overlay"
        lease_key: str,                        # session_id or overlay_id
        *,
        leased: bool = True,                   # False disables heartbeat pings
        ping_interval_s: float = 2.0,          # matches Kotlin LeaseWatchdog (2s ping / 4s timeout)
    ) -> None: ...

    async def _on_close(self) -> None: ...     # subclass hook tearing down Kotlin-side resource
    async def close(self) -> None: ...
    async def __aenter__(self) -> Self: ...    # starts heartbeat
    async def __aexit__(self, *_exc: object) -> None: ...
```

## Bridge, Loop & Pause State

Configuration and pause-sync helpers used by `sdk.init()`, `rei_rpc.py`, and `sdk.screen.sleep_ms()`.

```python
def configure(bridge: Any, root_dir: str) -> None:
    _state.configure(bridge, root_dir)

def set_loop(loop: asyncio.AbstractEventLoop | None) -> None:
    _state.set_loop(loop)

def set_paused(paused: bool) -> None:
    _state.set_paused(True)

def is_paused_cached() -> bool:            # non-blocking, safe in sync properties
    paused = _state.is_paused_cached()

async def is_paused() -> bool:             # queries bridge if pause not yet synced
    paused = await _state.is_paused()

async def wait_for_pause(
    timeout_s: float,
    slice_s: float = 0.1,                  # fallback poll slice if pause not synced
) -> bool:                                 # True if paused before timeout elapsed
    paused = await _state.wait_for_pause(1.0)

def get_bridge() -> Any: ...               # raises ServicePaused if uninitialized
def get_root_dir() -> str: ...
def get_scope() -> CallScope: ...
```

## Scope, Invocation & Error Helpers

Unified call helpers used by every `sdk.*` module.

```python
@contextmanager
def use_scope(
    scope: CallScope,
    *,
    clear_refs: bool = False,              # True -> fires clearRefs(scope.owner_id) on exit
) -> Iterator[CallScope]:
    with _state.use_scope(scope, clear_refs=True):
        ...

def invoke_nowait(
    method_name: str,
    *args: Any,
) -> None:                                 # fire-and-forget (safe from any thread)
    _state.invoke_nowait("toast", "Saved")

async def call_raw(
    method_name: str,
    *args: Any,
    action: str = "",
) -> dict[str, Any]:                       # raw {"ok", "data" | "code", "reason"} dict
    payload = await _state.call_raw("memList")

async def invoke(
    method_name: str,
    *args: Any,
    action: str = "",
    check_paused: bool = False,
) -> Any:                                  # returns data or raises mapped SdkError
    data = await _state.invoke("storageList", "Download", action="storage.list")

def format_error_json(
    exc: BaseException,
    *,
    include_err_type: bool = False,
    trace: str | None = None,
    max_trace_chars: int = 16000,
) -> str:                                  # JSON {"ok": False, "code", "error", "trace", ["err_type"]}
    err_json = _state.format_error_json(exc, include_err_type=True)
```
