# WhatsApp Adapter (`com.whatsapp.py`)

Source: [`app/src/main/python/adapters/com.whatsapp.py`](../../../app/src/main/python/adapters/com.whatsapp.py), [`app/src/main/java/com/anonymousx97/rei/session/AppAdapterHost.kt`](../../../app/src/main/java/com/anonymousx97/rei/session/AppAdapterHost.kt)

Bundled, SAF-editable adapter for `com.whatsapp`. Module-level `async def` functions serve as Kotlin-invoked host hooks (`extract_context`, `confirm_send`, `before_send`, `click_send`, `before_insert`); `WhatsAppContext` subclasses `sdk.Context` for single-hop plugin calls on `ctx`.

## Host Hook: `extract_context`

Runs **read-only**. Extracts chat title, DM/group kind, subtitle, tail message signatures (SHA-256-hashed immediately by Kotlin), contact photo bounds, input view ID, and quoted reply preview. Reuses `snap_json` when Kotlin already captured the screen.

```python
async def extract_context(
    snap_json: str | None = None,  # optional JSON snapshot (with ref/parent) from Kotlin originDump
) -> dict[str, Any] | None:        # {structured, key, kind, subtitle, subtitle_is_list, tail_items, region_bounds, input_view_id, reply_json} | None
    info = await extract_context(snap_json=pre_captured_json)
```

## Host Hook: `confirm_send`

Runs **read-only**. Delegates WhatsApp's `Reject` / `Insert` / `Send` prompt to `sdk.dialog.default_confirm_send(..., default_subtitle="WhatsApp", timeout_ms=60_000)`.

```python
async def confirm_send(
    trigger: str,                                # bare command name
    text: str,                                   # message text to confirm
    chat_label: str,                             # chat header title or package name
    reply: dict[str, Any] | str | None = None,   # optional quoted reply metadata
) -> str:                                        # JSON '{"choice":"allow"|"insert"|"reject","text":"..."}'
    raw = await confirm_send("py", "Hello!", "Dev Group", reply=reply_meta)
```

## Host Hook: `before_send`

Runs **read-only**. Captures the pre-write `com.whatsapp:id/send` button state (`view_id`, `desc`, `bounds`) as an opaque payload later passed to `click_send()` so it can detect WhatsApp's Mic → Send transition.

```python
async def before_send() -> dict[str, Any] | None:  # {"view_id": str, "desc": str | None, "bounds": dict} | None
    pre_state = await before_send()
```

## Host Hook: `click_send`

Polls `com.whatsapp:id/send` with pause-aware `sdk.sleep_ms()`, waits for Mic → Send `desc` flip when `pre_state` matched, and triggers `HostBridge.ctxCommitSend()` (which re-verifies Pause, Allowlist, `STRONG` chat match, `!isPassword`, and unchanged input).

```python
async def click_send(
    session_id: str,
    module_id: str,
    expected_text: str,
    pre_state: dict[str, Any] | str | None = None,  # opaque dict/JSON from before_send()
) -> str:                                           # "sent" or failure reason (e.g. "paused", "no_send_button", "send_button_unchanged")
    result = await click_send(session.id, "my_plugin", "Hello!", pre_state=pre_state)
```

## Host Hook: `before_insert`

Runs with `adapter_mode=True` (Kotlin allows only `SCROLL_FORWARD`/`SCROLL_BACKWARD` and gestures). Scrolls backward to locate `reply` and performs a swipe-to-reply gesture, verifying the quoted preview afterwards.

```python
async def before_insert(
    origin_key: str,
    origin_kind: str,                              # "dm" | "group" | ""
    reply: dict[str, Any] | str | None,            # {"sender", "snippet", "time"}; None returns "attached"
    budget_ms: int = 2500,                         # clamped to 0..3000 ms (max 8 scroll steps)
) -> str:                                          # "attached"|"already_attached"|"context_lost"|"warn:conflict"|"warn:ambiguous"|"warn:no_snippet"|"warn:not_found"|"warn:attach_failed"
    status = await before_insert("Dev Group", "group", {"sender": "Alice", "snippet": "Check PR"}, budget_ms=2500)
```

## `WhatsAppContext` (`CONTEXT_CLASS`)

`sdk.Context` subclass auto-instantiated for commands triggered inside `com.whatsapp`.

```python
class WhatsAppContext(sdk.Context):
    # Parse visible message rows ordered newest -> oldest
    async def read_messages(
        self,
        snap: sdk.Snapshot | None = None,  # reuse an existing snapshot if available
    ) -> list[sdk.Message]:
        msgs = await ctx.read_messages()

    # Scroll android:id/list using pause-aware waits and yield each distinct snapshot
    async def scroll(
        self,
        steps: int = 3,                    # -1 -> scroll until end/stop; >= 1 max steps
        direction: str = "backward",       # "backward" (older) | "forward"|"down"|"next"
    ) -> AsyncIterator[sdk.Snapshot]:
        async for snap in ctx.scroll(steps=5, direction="backward"):
            rows = await ctx.read_messages(snap)

    # Yield deduplicated matching Message objects (tagged with msg.index starting at 1)
    async def find_messages(
        self,
        query: str | None = None,          # substring or regex; None matches all
        *,
        limit: int | None = None,          # max matches to yield (None = unlimited)
        search_limit: int = 50,            # max messages scanned (-1 = unlimited)
        scroll: bool = True,               # True -> scrolls via self.scroll(steps=-1)
        regex: bool = False,               # True -> compile query with re.compile()
        budget_ms: int | None = None,      # wall-clock ms budget
    ) -> AsyncIterator[sdk.Message]:
        async for msg in ctx.find_messages("invoice", limit=3, search_limit=60, budget_ms=3000):
            sdk.log.info("%s: %s", msg.sender, msg.text)

    # Convenience wrapper (inherited from Context) returning the first match or None
    async def find_message(
        self,
        query: str | None = None,
        **kwargs: Any,
    ) -> sdk.Message | None:
        hit = await ctx.find_message("invoice", search_limit=60, budget_ms=3000)

    # Swipe-to-reply to message and route through ctx.send(..., confirm=confirm)
    async def reply_to(
        self,
        message: sdk.Message,              # must have non-empty .text (else raises ActionFailed)
        text: str,
        clear_input: bool = False,
        mark_done: bool = False,
        confirm: bool = True,              # True -> confirmation dialog before sending
    ) -> Any:
        await ctx.reply_to(hit, "On it!", confirm=True)
```
