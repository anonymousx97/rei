# App, Session & Top-Level SDK

Source: [`app/src/main/python/sdk/app.py`](../../../app/src/main/python/sdk/app.py), [`app/src/main/python/sdk/__init__.py`](../../../app/src/main/python/sdk/__init__.py)

Entry points for initializing the SDK, running blocking work off the `asyncio` loop, and registering package-scoped commands and event listeners.

## `init`

Initializes the Python SDK against Kotlin's `HostBridge` (or `rei_rpc.RpcBridge`) and `filesDir/python/`, and attaches the `sdk.log` handler. Called automatically by `PythonHost` during bootstrap.

```python
def init(
    bridge: Any,     # HostBridge or rei_rpc.RpcBridge proxy
    root_dir: str,   # path to filesDir/python/
) -> None:
    sdk.init(bridge, "/data/user/0/com.anonymousx97.rei/files/python")
```

## `to_thread`

Runs a blocking callable (such as `yt-dlp`, `requests`, or heavy disk/CPU work) in a worker thread so the `:python` `asyncio` event loop stays responsive.

```python
async def to_thread(
    fn: Any,         # blocking sync callable
    *args: Any,      # positional args forwarded to fn
    **kwargs: Any,   # keyword args forwarded to fn
) -> Any:            # return value from fn
    data = await sdk.to_thread(fetch_json, "https://example.com/api", timeout=10)
```

## `App` (`sdk.app`)

Top-level registrar singleton used by plugins and built-ins to create package-scoped `Session` objects.

```python
class App:
    def session(
        self,
        package: str,  # Android package name (e.g. "com.whatsapp") or "*" for all allowlisted apps
    ) -> Session:
        s = sdk.app.session("com.whatsapp")
        global_s = sdk.app.session("*")
```

## `Session`

Package-scoped command and event registrar returned by `sdk.app.session(package)`. Handlers should prefer `async def`; plain sync `def` handlers are auto-wrapped via `asyncio.to_thread()`.

```python
class Session:
    package: str  # target Android package name or "*"

    # Decorator usage with default global prefix
    def cmd(
        self,
        name: str,            # matches ^[A-Za-z0-9_-]{1,48}$
        *,
        match: str = "start", # "start" | "exact" | "end" | "any"
    ) -> Callable[..., Any]:
        @s.cmd("hello", match="end")
        async def hello(ctx):
            await ctx.insert(f"Hello, {ctx.input.strip() or 'world'}!")

    # Full decorator options (custom prefixes, closing delimiter, manual clearing)
    def cmd(
        self,
        name: str,                                                  # matches ^[A-Za-z0-9_-]{1,48}$
        fn: Callable[..., Any] | None = None,                       # pass directly instead of decorating
        *,
        prefix: str | list[str] | tuple[str, ...] | None = None,    # None -> user's global prefix (default ".")
        suffix: str | None = None,                                  # optional closing delimiter (e.g. "$")
        match: str = "start",                                       # "start" | "exact" | "end" | "any"
        auto_clear: bool = True,                                    # True -> host clears matched trigger span
    ) -> Callable[..., Any]:
        @s.cmd("py", prefix=["!", "."], suffix="$", match="start", auto_clear=True)
        async def eval_py(ctx):
            await ctx.insert(str(eval(ctx.input)))

    # Direct (non-decorator) registration
    def cmd(
        self,
        name: str,
        fn: Callable[..., Any] | None = None,
    ) -> Callable[..., Any]:
        async def ping(ctx):
            await ctx.insert("pong!")

        s.cmd("ping", ping)

    # Subscribe to host events for this session's package (or "*")
    def on(
        self,
        event_name: str,                      # non-empty event name (e.g. "share_received")
        fn: Callable[..., Any] | None = None, # handler receiving sdk.Event; decorator or direct call
    ) -> Callable[..., Any]:
        @s.on("share_received")
        async def on_share(event):
            sdk.log.info("shared %s (%s)", event.type, event.payload)
```
