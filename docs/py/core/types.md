# Core Data Types

Source: [`app/src/main/python/sdk/types.py`](../../../app/src/main/python/sdk/types.py)

Shared string, enum, and dataclass models passed across commands, events, adapters, `MemStore`, and `ConfinedStorage`.

## `Command`

`str` subclass carrying the command's opening prefix and optional closing suffix.

```python
class Command(str):
    prefix: str          # opening trigger prefix (e.g. ".")
    suffix: str | None   # optional closing delimiter (e.g. "$")

    def __new__(
        cls,
        name: str,                 # bare command name without prefix/suffix
        prefix: str = "",
        suffix: str | None = None,
    ) -> Self:
        cmd = Command("py", prefix=".", suffix="$")

    def with_trigger(
        self,
        suffix: bool = False,      # True -> include closing suffix when present
    ) -> str:
        full = ctx.cmd.with_trigger(suffix=True)  # ".py$"
```

## `ContextMatch`

`StrEnum` returned by `ctx.is_same_chat()` and `chat.is_same()`.

```python
class ContextMatch(StrEnum):
    STRONG = "STRONG"       # same verified chat/context
    AMBIGUOUS = "AMBIGUOUS" # insufficient structure to prove equality
    MISMATCH = "MISMATCH"   # different chat, paused, or expired

    @classmethod
    def from_raw(
        cls,
        value: Any,  # ContextMatch | raw string (unknown values map to MISMATCH)
    ) -> ContextMatch:
        status = ContextMatch.from_raw("STRONG")
```

## `Bounds`

Screen-space integer rectangle used on nodes, chats, messages, and screenshot regions. Truthy only when `right > left` and `bottom > top`.

```python
@dataclass
class Bounds:
    left: int = 0
    top: int = 0
    right: int = 0
    bottom: int = 0

    width: int                   # max(0, right - left)
    height: int                  # max(0, bottom - top)
    center: tuple[float, float]  # ((left + right) / 2.0, (top + bottom) / 2.0)

    def is_valid(self) -> bool:
        ok = bool(bounds) and bounds.is_valid()

    def to_dict(self) -> dict[str, int]:
        raw = bounds.to_dict()  # {"left": ..., "top": ..., "right": ..., "bottom": ...}

    @classmethod
    def from_dict(
        cls,
        data: Bounds | dict[str, Any] | None,
    ) -> Bounds | None:
        b = Bounds.from_dict({"left": 0, "top": 10, "right": 100, "bottom": 60})
```

## `Chat`

Typed chat fingerprint attached to `ctx.chat` and `msg.chat`. Bound to `ctx` so `is_same()` can query the host live.

```python
@dataclass
class Chat:
    package: str = ""
    key: str | None = None              # header/chat title
    kind: str | None = None             # "dm" | "group" | None
    subtitle: str | None = None         # status or member list
    subtitle_is_list: bool = False
    structured: bool = False            # True if adapter identified chat structure
    has_pfp: bool = False
    photo_bounds: Bounds | None = None

    id: str | None                      # alias for .key
    title: str | None                   # alias for .key

    async def is_same(self) -> ContextMatch:
        same = await ctx.chat.is_same()

    async def screenshot_photo(
        self,
        quality: int = 80,              # clamped to 30..95 in Kotlin
    ) -> str | None:                    # MemStore mem_id, or None if photo_bounds invalid
        art_id = await ctx.chat.screenshot_photo(quality=85)

    def to_dict(self) -> dict[str, Any]:
        payload = ctx.chat.to_dict()

    @classmethod
    def from_dict(
        cls,
        data: Chat | dict[str, Any] | None,
        *,
        package: str = "",
        ctx: Any = None,
    ) -> Chat:
        chat = Chat.from_dict({"key": "Dev", "kind": "group"}, package="com.whatsapp", ctx=ctx)
```

## `Message`

Represents either the triggering composer message (`ctx.message`), a quoted reply (`ctx.reply_to_message`), or a parsed row from `ctx.read_messages()` / `ctx.find_messages()`.

```python
@dataclass
class Message:
    text: str = ""                      # raw message text
    input: str = ""                     # command arguments without trigger
    sender: str | None = None           # sender name or "me"
    time: str | None = None
    is_me: bool = False
    kind: str | None = None             # adapter row kind (if any)
    chat: Chat | None = None
    reply_to_message: Message | None = None
    bounds: Bounds | None = None
    sig: str | None = None              # adapter deduplication signature
    index: int | None = None            # 1-based match index from find_messages()

    from_user: str | None               # alias for .sender
    is_reply: bool                      # reply_to_message is not None
    text_list: list[str]                # cached text.split()
    flags: list[str]                    # line-0 flags (ignores numeric "-5", stops at "--")
    filtered: str                       # input with line-0 flags removed

    def get_flag_value(
        self,
        flag: str,
    ) -> str | None:
        val = msg.get_flag_value("-t")

    async def reply(
        self,
        text: str,
        clear_input: bool = False,
        mark_done: bool = False,
        confirm: bool = True,           # True -> prompt Reject/Insert/Send
    ) -> Any:
        await msg.reply("Got it!", confirm=True)

    async def insert(
        self,
        text: str,
        clear_input: bool = False,
        mark_done: bool = False,
    ) -> Any:
        await msg.insert("Draft reply")

    def to_reply_dict(self) -> dict[str, str]:  # {"snippet": str, optional "sender", "time"}
        rep = msg.to_reply_dict()

    def to_dict(self) -> dict[str, Any]:
        raw = msg.to_dict()

    @classmethod
    def from_reply_dict(
        cls,
        data: Message | dict[str, Any] | None,
        *,
        chat: Chat | None = None,
        ctx: Any = None,
    ) -> Message | None:
        q = Message.from_reply_dict({"sender": "Alice", "snippet": "hi"}, ctx=ctx)

    @classmethod
    def from_dict(
        cls,
        data: Message | dict[str, Any],
        *,
        chat: Chat | None = None,
        ctx: Any = None,
    ) -> Message:
        m = Message.from_dict({"text": "hello", "sender": "Bob"}, ctx=ctx)
```

## `Event`

Payload passed to `@s.on(event_name)` handlers.

```python
@dataclass
class Event:
    package: str          # source package or "*"
    type: str             # event name
    payload: Any = None   # parsed JSON object/value, or raw string if invalid JSON
    raw_payload: str = "" # unparsed JSON string
```

## `MemEntry`

Metadata returned by `sdk.mem.info()` and `sdk.mem.list()`.

```python
@dataclass
class MemEntry:
    id: str
    mime: str = ""
    name: str = ""
    size: int = 0         # bytes
    created_at: int = 0   # epoch ms
    expires_at: int = 0   # epoch ms

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> MemEntry:
        entry = MemEntry.from_dict({"id": "abc", "mime": "image/png", "size": 1024})
```

## `StorageEntry`

Directory entry returned by `sdk.storage.list()`.

```python
@dataclass
class StorageEntry:
    name: str             # basename
    path: str             # path relative to shared external storage root
    dir: bool = False     # True for directories
    size: int = 0         # bytes (0 for directories)
    mtime: int = 0        # last modified epoch ms

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> StorageEntry:
        entry = StorageEntry.from_dict({"name": "a.mp4", "path": "Download/a.mp4", "size": 4096})
```
