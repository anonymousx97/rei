# Loader (`sdk.loader`) *(Internal)*

Source: [`app/src/main/python/sdk/loader.py`](../../../app/src/main/python/sdk/loader.py)

Parses module metadata safely via `ast.literal_eval`, hot-loads plugins/built-ins/adapters/tasks (registering `sys.modules` before exec for Python 3.13 `@dataclass` support), and invokes adapter hooks and standalone tasks.

## `read_meta` & `read_meta_json`

Reads top-level uppercase config globals without executing module code (rejects non-`.py`, > 2 MB, or binary files containing `\x00`).

```python
def read_meta(
    file_path: str | Path,
) -> dict[str, Any]:  # keys: id, name, version, author, description, enabled, apps, triggers, commands, reqs, env, schedule, events, on_launch, on_leave, allow_multiple, file, path
    meta = sdk.loader.read_meta("/data/user/0/com.anonymousx97.rei/files/python/plugins/hello.py")

def read_meta_json(
    file_path: str,
) -> str:             # JSON {"ok": True, "data": meta} | {"ok": False, "error": str}
    raw = sdk.loader.read_meta_json(file_path)
```

## `reload_all` & `reload_scope`

Hot-reloads all module buckets or a single tab scope and returns the updated metadata, trigger index, events, and isolated load errors.

```python
async def reload_all(
    global_prefix: str = ".",
) -> str:  # JSON {"ok", "builtins", "plugins", "adapters", "tasks", "triggers", "events", "errors"}
    raw = await sdk.loader.reload_all(".")

async def reload_scope(
    scope: str,                # "plugins" | "builtins" | "adapters" | "tasks" | "all"
    global_prefix: str = ".",
) -> str:                      # JSON scoped result + "errors"
    raw = await sdk.loader.reload_scope("plugins", ".")
```

## Adapter & Error Helpers

Resolves per-app `Context` subclasses, invokes host adapter hooks with enforced `adapter_mode`/`read_only` scopes, and reads stored tracebacks.

```python
def get_error_trace(
    module_id: str,          # e.g. "plugin:hello" | "adapter:com.whatsapp" | "task:remind"
) -> str | None:
    trace = sdk.loader.get_error_trace("adapter:com.whatsapp")

def get_adapter_error(
    package_name: str,       # returns last non-blank line of adapter error trace
) -> str | None:
    summary = sdk.loader.get_adapter_error("com.whatsapp")

def get_context_class(
    package_name: str,       # returns CONTEXT_CLASS / Context subclass, or base Context on miss/error
) -> type[Context]:
    ctx_cls = sdk.loader.get_context_class("com.whatsapp")

async def call_adapter(
    package_name: str,
    func_name: str,          # "extract_context" (RO) | "before_send" (RO) | "confirm_send" (RO) | "before_insert" (RW scroll/gesture) | "click_send" (RW)
    *args: Any,
) -> str | None:             # str directly, JSON-encoded result, or None
    raw = await sdk.loader.call_adapter("com.whatsapp", "extract_context")
```

## `run_task`

Loads (with mtime/size cache) and invokes `filesDir/python/tasks/<task_id>.py` `main(*args, **kwargs)` inside an isolated `job:<job_id>` `CallScope`.

```python
async def run_task(
    job_id: str,
    task_id: str,
    args_json: str = "[]",   # JSON array string
    kwargs_json: str = "{}", # JSON object string
) -> str:                    # JSON {"ok": True} | {"ok": False, "code", "error", ["trace"]}
    raw = await sdk.loader.run_task("job-1234", "remind", '["Buy eggs"]', "{}")
```
