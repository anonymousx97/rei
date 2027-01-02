# Dispatcher (`sdk.dispatcher`) *(Internal)*

Source: [`app/src/main/python/sdk/dispatcher.py`](../../../app/src/main/python/sdk/dispatcher.py)

In-memory registry of loaded commands and events plus coroutine-native dispatch (auto-wrapping plain sync handlers via `asyncio.to_thread()`). Called primarily by `sdk.app`, `sdk.loader`, and `rei_rpc.py`.

## `CommandEntry` & `EventEntry`

Frozen dataclasses stored in the dispatcher registry.

```python
@dataclass(frozen=True)
class CommandEntry:
    cmd_id: str                  # "<module_id>:<seq>"
    module_id: str
    is_builtin: bool
    package: str                 # Android package name or "*"
    name: str                    # bare command name
    prefix: str                  # custom prefix or "" (uses global prefix)
    suffix: str | None
    match_mode: str              # "start" | "exact" | "end" | "any"
    auto_clear: bool
    handler: Callable[..., Any]
    doc: str = ""

@dataclass(frozen=True)
class EventEntry:
    module_id: str
    package: str
    event_name: str
    handler: Callable[..., Any]
```

## Registration & Index Functions

Scoped module registration, cleanup, and trigger-index construction consumed by Kotlin's `CommandManager` / `ModuleRuntime`.

```python
@contextmanager
def registration_scope(
    module_id: str,
    is_builtin: bool,
) -> Iterator[None]:
    with dispatcher.registration_scope("hello", False):
        ...

def current_registration_target() -> tuple[str, bool]:  # (module_id, is_builtin)
    mod_id, is_builtin = dispatcher.current_registration_target()

def clear_all() -> None:
    dispatcher.clear_all()

def clear_module(module_id: str) -> None:
    dispatcher.clear_module("hello")

def module_ids_for_bucket(is_builtin: bool) -> set[str]:
    plugin_ids = dispatcher.module_ids_for_bucket(is_builtin=False)

def register_command(
    *,
    module_id: str,
    is_builtin: bool,
    package: str,
    name: str,
    prefix: str,                  # "" -> falls back to global_prefix in build_index()
    suffix: str | None,
    match_mode: str,              # "start" | "exact" | "end" | "any"
    auto_clear: bool,
    handler: Callable[..., Any],
) -> str:                         # generated cmd_id
    cid = dispatcher.register_command(
        module_id="hello", is_builtin=False, package="*",
        name="hi", prefix="", suffix=None, match_mode="start",
        auto_clear=True, handler=fn,
    )

def register_event(
    *,
    module_id: str,
    package: str,
    event_name: str,
    handler: Callable[..., Any],
) -> None:
    dispatcher.register_event(module_id="hello", package="*", event_name="share_received", handler=fn)

def build_index(
    global_prefix: str = ".",
) -> dict[str, Any]:              # {"triggers": list[dict] (longest first), "events": dict[str, list[str]]}
    index = dispatcher.build_index(".")
```

## Dispatch Entry Points (Called by Kotlin / `rei_rpc.py`)

Executes a registered command or matching event handlers inside an isolated `CallScope` (`clear_refs=True`).

```python
async def dispatch_command(
    cmd_id: str,     # entry key from build_index()
    ctx_json: str,   # serialized command Context payload from Kotlin
) -> str:            # JSON {"ok": True, "acted": bool, "returned": str | None} or error JSON
    res = await dispatcher.dispatch_command("hello:1", ctx_json)

async def dispatch_event(
    package_name: str,
    event_name: str,
    payload_json: str,
) -> str:            # JSON {"ok": bool, "count": int, "errors": list[dict]}
    res = await dispatcher.dispatch_event("*", "share_received", payload_json)
```
