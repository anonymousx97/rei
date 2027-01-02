# Context & NotifyHandle

Source: [`app/src/main/python/sdk/context.py`](../../../app/src/main/python/sdk/context.py)

Bound command execution context passed to every `@s.cmd(...)` handler, plus `NotifyHandle` for updating deferred notifications in place. For `DisplayHandle` returned by `ctx.display()`, see [`ui/display.md`](../ui/display.md).

## `Context`

App-agnostic command context populated from Kotlin's trigger payload (`meta`). App adapters under `adapters/<package>.py` subclass `Context` to implement `read_messages`, `scroll`, `find_messages`, and `reply_to`.

```python
class Context:
    # Core metadata & parsed command fields
    id: str                           # unique session ID
    package: str                      # triggering Android package name
    app_name: str                     # display label (falls back to package)
    cmd: Command                      # bare command name carrying .prefix / .suffix
    before: str                       # composer text before the matched trigger
    after: str                        # composer text after the matched trigger
    chat: Chat                        # typed chat fingerprint object
    reply_to_message: Message | None  # quoted reply preview, or None
    is_reply: bool                    # True when a reply preview is attached
    message: Message                  # full trigger Message (.text, .input, .filtered, .flags)
    dump: Snapshot | None             # snapshot captured at trigger time, if provided

    # Read-only properties & convenience delegates
    acted: bool                       # True after a mutating ctx action ran
    paused: bool                      # lock-free cached Global Pause flag (poll inside loops)
    text: str                         # raw text including trigger (message.text)
    input: str                        # command args without trigger (message.input)
    filtered: str                     # input without leading-line flags (message.filtered)
    text_list: list[str]              # text.split()
    flags: list[str]                  # leading-line flag tokens (ignores "-5", stops at "--")
    reply_text: str                   # reply_to_message.text or ""
    reply_text_list: list[str]        # reply_to_message.text_list or []
    chat_id: str | None               # chat.key
    task_id: str                      # f"{chat_id or package}-{id}"
    overlay: module                   # shortcut to sdk.overlay

    # Fetch value immediately after a flag token in ctx.input
    def get_flag_value(
        self,
        flag: str,        # e.g. "-t"
    ) -> str | None:
        raw_time = ctx.get_flag_value("-t")

    # Check whether the user navigated away from the originating chat
    async def is_context_changed(self) -> bool:
        if ctx.paused or await ctx.is_context_changed():
            return

    # Live STRONG / AMBIGUOUS / MISMATCH fingerprint comparison (does not check pause)
    async def is_same_chat(self) -> ContextMatch:
        match = await ctx.is_same_chat()
        if match == sdk.ContextMatch.STRONG:
            await ctx.insert("still here")

    # Low-level bridge call helper used by all ctx.* methods (raises SdkError on failure)
    async def invoke(
        self,
        method_name: str,            # HostBridge RPC method name
        *args: Any,                  # positional RPC args
        action: str = "",            # action label attached to raised SdkError
        mutates: bool = False,       # True -> sets ctx.acted = True on success
        check_paused: bool = True,   # raise ServicePaused before calling host
        check_context: bool = False, # raise ContextMismatch if chat changed
    ) -> Any:
        res = await ctx.invoke("ctxInsert", ctx._module_id, ctx.id, "hi", False, False, action="insert", mutates=True)

    # Insert text into the active composer without sending
    async def insert(
        self,
        text: str,                 # text to insert
        clear_input: bool = False, # True -> clear composer before inserting
        mark_done: bool = False,   # True -> close session after insert
    ) -> Any:
        await ctx.insert("Hello!", clear_input=False, mark_done=True)

    # Send text (prompts user via confirm_send() by default; Kotlin re-verifies all invariants)
    async def send(
        self,
        text: str,                                    # message text to send
        clear_input: bool = False,                    # True -> clear composer before writing
        mark_done: bool = False,                      # True -> close session after send
        reply: Message | dict[str, Any] | None = None,# quoted target (Message or {"snippet", "sender", "time"})
        confirm: bool = True,                         # True -> prompt Reject/Insert/Send; False -> auto-send directly
    ) -> Any:
        await ctx.send("On it!")
        await ctx.send("Got it", reply=ctx.reply_to_message, confirm=False)

    # Post a notification with title auto-filled from cmd, chat.key, and app_name
    async def notify(
        self,
        body: str,                                                                             # main notification text
        *,
        sub_text: str | None = None,                                                           # header line
        big_text: str | None = None,                                                           # expandable body
        progress: tuple[int, int, bool] | None = None,                                         # (current, max, indeterminate)
        ongoing: bool = False,
        auto_cancel: bool = True,
        silent: bool = True,
        buttons: list[NotificationButton | tuple[str, Callable[[], Any]]] | None = None,       # max 3 buttons
        on_tap: Callable[[], Any] | None = None,                                               # RAM-only callback
        on_dismiss: Callable[[], Any] | None = None,                                           # RAM-only callback
        notif_id: NotificationHandle | int | None = None,                                      # update existing notification
    ) -> NotificationHandle:
        note = await ctx.notify("Downloading...", progress=(25, 100, False))

    # Save RAM-only output to a deferred Insert/Copy notification (chat changed)
    async def notify_context_changed(
        self,
        text: str,                               # deferred payload text (RAM only)
        clear_input: bool = False,               # True -> enforces pause check before clearing
        mark_done: bool = False,                 # True -> close live session
        edit_id: NotifyHandle | str | None = None, # update existing deferred notification
    ) -> NotifyHandle:
        handle = await ctx.notify_context_changed("Draft result")
        await handle.edit("Updated result", mark_done=True)

    # Clear the active input field
    async def clear_input(self) -> bool:
        await ctx.clear_input()

    # Replace input field text and optionally store an undo snapshot
    async def set_text(
        self,
        text: str,                     # replacement text
        undo_text: str | None = None,  # previous text saved for .undo
    ) -> bool:
        await ctx.set_text("", undo_text=ctx.before)

    # Paste clipboard contents while preserving keep_prefix
    async def paste(
        self,
        keep_prefix: str = "",         # text kept before pasted content
        undo_text: str | None = None,  # previous text saved for .undo
    ) -> bool:
        await ctx.paste(ctx.before)

    # Toggle back to previous text stored for this field
    async def undo(
        self,
        current_text: str = "",  # current field text for toggle swap
    ) -> bool:
        await ctx.undo(ctx.before)

    # Pull FIFO STRONG-matching deferred background results for this chat
    async def fg(
        self,
        preceding_text: str = "",  # composer text kept ahead of restored output
    ) -> Any:
        await ctx.fg(ctx.before)

    # Create a live floating status pill handle (see ui/display.md)
    def display(
        self,
        text: str | None = None,  # None -> "<cmd>: working..."; capped at 120 chars
    ) -> DisplayHandle:
        async with ctx.display("Working...") as d:
            await d.progress("Halfway", 1, 2)

    # Capture a snapshot scoped to ctx.package
    async def snapshot(
        self,
        raw: bool = False,         # True -> include hidden/unlabeled nodes
        tree: bool = False,        # True -> nested .root tree instead of flat .nodes
        max_nodes: int = 600,      # clamped to 1..1500 in Kotlin
        max_depth: int = 40,       # clamped to host max depth
        include_ref: bool = True,  # True -> attach node .ref and .parent for actions
    ) -> Snapshot:
        snap = await ctx.snapshot(max_nodes=800, include_ref=True)

    # Adapter-implemented hooks (raise AdapterError on base Context)
    async def read_messages(
        self,
        snap: Snapshot | None = None,  # reuse an existing snapshot if already captured
    ) -> list[Message]:
        msgs = await ctx.read_messages()

    def scroll(
        self,
        steps: int = 3,               # -1 -> scroll until end/stop; >=1 max steps
        direction: str = "backward",  # "backward" | "up" | "prev" | "forward" | "down" | "next"
    ) -> AsyncIterator[Snapshot]:
        async for snap in ctx.scroll(steps=5, direction="backward"):
            msgs = await ctx.read_messages(snap)

    def find_messages(
        self,
        query: str | None = None,     # substring or regex pattern; None matches all
        *,
        limit: int | None = None,     # max matches to yield (None = unlimited)
        search_limit: int = 50,       # max messages scanned (-1 = unlimited)
        scroll: bool = True,          # True -> scroll history automatically
        regex: bool = False,          # True -> compile query with re.compile()
        budget_ms: int | None = None, # wall-clock time budget in ms
    ) -> AsyncIterator[Message]:
        async for msg in ctx.find_messages("TODO", limit=5, search_limit=100, budget_ms=3000):
            sdk.log.info("#%s %s", msg.index, msg.text)

    async def find_message(
        self,
        query: str | None = None,  # forwards all kwargs to find_messages(..., limit=1)
        **kwargs: Any,             # search_limit, scroll, regex, budget_ms
    ) -> Message | None:
        hit = await ctx.find_message("invoice", search_limit=60, budget_ms=2500)

    async def reply_to(
        self,
        message: Message,          # target Message to quote-reply to
        text: str,                 # reply body
        clear_input: bool = False,
        mark_done: bool = False,
        confirm: bool = True,      # True -> confirmation prompt before sending
    ) -> Any:
        await ctx.reply_to(hit, "Found it!", confirm=True)
```

## `NotifyHandle`

Handle returned by `ctx.notify_context_changed()`. Allows updating the deferred notification payload in place.

```python
class NotifyHandle:
    id: str  # deferred notification session ID

    async def edit(
        self,
        text: str,                 # replacement deferred payload
        clear_input: bool = False, # True -> pause-checked input clear
        mark_done: bool = False,   # True -> close live session
    ) -> NotifyHandle:             # returns self
        await handle.edit("Final text", mark_done=True)
```
