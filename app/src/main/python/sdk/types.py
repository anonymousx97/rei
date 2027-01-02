from __future__ import annotations

import json
from dataclasses import dataclass, field
from enum import StrEnum
from functools import cached_property
from typing import Any, Self

from .errors import ActionFailed, AdapterError


class Command(str):
    """Command name string carrying its opening/closing trigger metadata."""

    prefix: str
    suffix: str | None

    def __new__(cls, name: str, prefix: str = "", suffix: str | None = None) -> Self:
        obj = super().__new__(cls, str(name))
        obj.prefix = str(prefix or "")
        obj.suffix = str(suffix) if suffix else None
        return obj

    def with_trigger(self, suffix: bool = False) -> str:
        """Return command with opening trigger prefix (and optional closing suffix)."""
        base = f"{self.prefix}{self}"
        return f"{base}{self.suffix}" if (suffix and self.suffix) else base


class ContextMatch(StrEnum):
    STRONG = "STRONG"
    AMBIGUOUS = "AMBIGUOUS"
    MISMATCH = "MISMATCH"

    @classmethod
    def from_raw(cls, value: Any) -> ContextMatch:
        if isinstance(value, cls):
            return value
        text = str(value).strip().upper()
        try:
            return cls(text)
        except ValueError:
            return cls.MISMATCH


@dataclass
class Bounds:
    left: int = 0
    top: int = 0
    right: int = 0
    bottom: int = 0

    @property
    def width(self) -> int:
        return max(0, self.right - self.left)

    @property
    def height(self) -> int:
        return max(0, self.bottom - self.top)

    @property
    def center(self) -> tuple[float, float]:
        return ((self.left + self.right) / 2.0, (self.top + self.bottom) / 2.0)

    def is_valid(self) -> bool:
        return self.right > self.left and self.bottom > self.top

    def to_dict(self) -> dict[str, int]:
        return {
            "left": int(self.left),
            "top": int(self.top),
            "right": int(self.right),
            "bottom": int(self.bottom),
        }

    @classmethod
    def from_dict(cls, data: Bounds | dict[str, Any] | None) -> Bounds | None:
        if isinstance(data, cls):
            return data
        if not isinstance(data, dict):
            return None
        try:
            return cls(
                left=int(data.get("left", 0)),
                top=int(data.get("top", 0)),
                right=int(data.get("right", 0)),
                bottom=int(data.get("bottom", 0)),
            )
        except (TypeError, ValueError):
            return None

    def __bool__(self) -> bool:
        return self.is_valid()


def _is_flag_token(tok: str) -> bool:
    if not tok.startswith("-") or len(tok) < 2 or tok == "--":
        return False
    try:
        float(tok)
        return False
    except ValueError:
        return True


def _parse_first_line_flags(text: str) -> tuple[list[str], str]:
    if not text:
        return [], ""
    lines = text.split("\n", maxsplit=1)
    tokens = lines[0].split()
    flags: list[str] = []
    kept: list[str] = []
    stop_flags = False
    for tok in tokens:
        if not stop_flags and tok == "--":
            stop_flags = True
            continue
        if not stop_flags and _is_flag_token(tok):
            flags.append(tok)
        else:
            kept.append(tok)
    lines[0] = " ".join(kept)
    return flags, "\n".join(lines).strip()


def _opt_str(data: dict[str, Any], *keys: str) -> str | None:
    for key in keys:
        val = data.get(key)
        if val:
            return str(val)
    return None


def _rebind(obj: Any, *, chat: Any = None, ctx: Any = None) -> Any:
    if ctx is not None and obj._ctx is None:
        obj._ctx = ctx
    if chat is not None and hasattr(obj, "chat") and obj.chat is None:
        obj.chat = chat
    return obj


@dataclass
class Chat:
    package: str = ""
    key: str | None = None
    kind: str | None = None
    subtitle: str | None = None
    subtitle_is_list: bool = False
    structured: bool = False
    has_pfp: bool = False
    photo_bounds: Bounds | None = None
    _ctx: Any = field(default=None, repr=False, compare=False)

    @property
    def id(self) -> str | None:
        return self.key

    @property
    def title(self) -> str | None:
        return self.key

    async def is_same(self) -> ContextMatch:
        if self._ctx is None:
            return ContextMatch.MISMATCH
        return await self._ctx.is_same_chat()

    async def screenshot_photo(self, quality: int = 80) -> str | None:
        if self.photo_bounds is None or not self.photo_bounds.is_valid():
            return None
        from . import screen

        return await screen.screenshot(bounds=self.photo_bounds.to_dict(), quality=quality)

    def to_dict(self) -> dict[str, Any]:
        return {
            "package": self.package,
            "key": self.key,
            "kind": self.kind,
            "subtitle": self.subtitle,
            "subtitle_is_list": self.subtitle_is_list,
            "structured": self.structured,
            "has_pfp": self.has_pfp,
            "photo_bounds": self.photo_bounds.to_dict() if self.photo_bounds is not None else None,
        }

    @classmethod
    def from_dict(
        cls,
        data: Chat | dict[str, Any] | None,
        *,
        package: str = "",
        ctx: Any = None,
    ) -> Chat:
        if isinstance(data, cls):
            _rebind(data, ctx=ctx)
            if package and not data.package:
                data.package = package
            return data
        if not isinstance(data, dict):
            return cls(package=package, _ctx=ctx)
        photo_bounds = Bounds.from_dict(data.get("photo_bounds") or data.get("region_bounds"))
        valid_bounds = photo_bounds if (photo_bounds is not None and photo_bounds.is_valid()) else None
        return cls(
            package=str(data.get("package") or package or ""),
            key=_opt_str(data, "key"),
            kind=_opt_str(data, "kind"),
            subtitle=_opt_str(data, "subtitle"),
            subtitle_is_list=bool(data.get("subtitle_is_list", False)),
            structured=bool(data.get("structured", False)),
            has_pfp=bool(data.get("has_pfp", False)) or valid_bounds is not None,
            photo_bounds=valid_bounds,
            _ctx=ctx,
        )

    def __str__(self) -> str:
        return json.dumps(self.to_dict(), indent=2, ensure_ascii=False, default=str)


@dataclass
class Message:
    text: str = ""
    input: str = ""
    sender: str | None = None
    time: str | None = None
    is_me: bool = False
    kind: str | None = None
    chat: Chat | None = None
    reply_to_message: Message | None = None
    bounds: Bounds | None = None
    sig: str | None = None
    index: int | None = None
    _ctx: Any = field(default=None, repr=False, compare=False)

    @property
    def from_user(self) -> str | None:
        return self.sender

    @property
    def is_reply(self) -> bool:
        return self.reply_to_message is not None

    @cached_property
    def text_list(self) -> list[str]:
        return self.text.split() if self.text else []

    @cached_property
    def _parsed_flags(self) -> tuple[list[str], str]:
        return _parse_first_line_flags(self.input)

    @property
    def flags(self) -> list[str]:
        return list(self._parsed_flags[0])

    @property
    def filtered(self) -> str:
        return self._parsed_flags[1]

    def get_flag_value(self, flag: str) -> str | None:
        tokens = self.input.split() if self.input else []
        try:
            idx = tokens.index(flag)
        except ValueError:
            return None
        next_idx = idx + 1
        return tokens[next_idx] if next_idx < len(tokens) else None

    async def reply(self, text: str, clear_input: bool = False, mark_done: bool = False, confirm: bool = True) -> Any:
        if self._ctx is None:
            raise AdapterError(action="reply", reason="message_not_bound")
        return await self._ctx.reply_to(self, text, clear_input=clear_input, mark_done=mark_done, confirm=confirm)

    async def insert(self, text: str, clear_input: bool = False, mark_done: bool = False) -> Any:
        if self._ctx is None:
            raise ActionFailed(action="insert", reason="message_not_bound")
        return await self._ctx.insert(text, clear_input=clear_input, mark_done=mark_done)

    def to_reply_dict(self) -> dict[str, str]:
        if not self.text:
            raise ActionFailed(action="reply", reason="invalid_reply")
        out: dict[str, str] = {"snippet": self.text}
        if not self.is_me and self.sender and self.sender != "me":
            out["sender"] = self.sender
        if self.time:
            out["time"] = self.time
        return out

    def to_dict(self) -> dict[str, Any]:
        return {
            "text": self.text,
            "input": self.input,
            "sender": self.sender,
            "time": self.time,
            "is_me": self.is_me,
            "kind": self.kind,
            "chat": self.chat.to_dict() if self.chat is not None else None,
            "reply_to_message": (self.reply_to_message.to_dict() if self.reply_to_message is not None else None),
            "bounds": self.bounds.to_dict() if self.bounds is not None else None,
            "sig": self.sig,
            "index": self.index,
        }

    @classmethod
    def from_reply_dict(
        cls,
        data: Message | dict[str, Any] | None,
        *,
        chat: Chat | None = None,
        ctx: Any = None,
    ) -> Message | None:
        if data is None:
            return None
        if isinstance(data, cls):
            return _rebind(data, chat=chat, ctx=ctx)
        if not isinstance(data, dict):
            return None
        raw_snippet = data.get("snippet") if data.get("snippet") is not None else data.get("text")
        snippet = str(raw_snippet) if raw_snippet is not None else ""
        sender = _opt_str(data, "sender", "from_user")
        return cls(
            text=snippet,
            input=snippet,
            sender=sender,
            time=_opt_str(data, "time"),
            is_me=bool(data.get("is_me", False)) or sender == "me",
            chat=chat,
            _ctx=ctx,
        )

    @classmethod
    def from_dict(
        cls,
        data: Message | dict[str, Any],
        *,
        chat: Chat | None = None,
        ctx: Any = None,
    ) -> Message:
        if isinstance(data, cls):
            return _rebind(data, chat=chat, ctx=ctx)
        raw_text = data.get("text")
        text = str(raw_text) if raw_text is not None else ""
        raw_input = data.get("input")
        raw_idx = data.get("index")
        quoted: Message | None = None
        if isinstance(data.get("reply_to_message"), (dict, Message)):
            quoted = cls.from_reply_dict(data["reply_to_message"], chat=chat, ctx=ctx)
        elif data.get("quoted_text") or data.get("quoted_sender"):
            q_text = data.get("quoted_text", "")
            quoted = cls(text=q_text, input=q_text, sender=_opt_str(data, "quoted_sender"), chat=chat, _ctx=ctx)
        return cls(
            text=text,
            input=str(raw_input) if raw_input is not None else text,
            sender=_opt_str(data, "sender", "from_user"),
            time=_opt_str(data, "time"),
            is_me=bool(data.get("is_me", False)),
            kind=_opt_str(data, "kind"),
            chat=chat,
            reply_to_message=quoted,
            bounds=Bounds.from_dict(data.get("bounds")),
            sig=_opt_str(data, "sig"),
            index=int(raw_idx) if isinstance(raw_idx, int) else None,
            _ctx=ctx,
        )

    def __str__(self) -> str:
        return json.dumps(self.to_dict(), indent=2, ensure_ascii=False, default=str)


@dataclass
class Event:
    package: str
    type: str
    payload: Any = None
    raw_payload: str = ""

    def __str__(self) -> str:
        return json.dumps(
            {"package": self.package, "type": self.type, "payload": self.payload},
            indent=2,
            ensure_ascii=False,
            default=str,
        )


@dataclass
class MemEntry:
    id: str
    mime: str = ""
    name: str = ""
    size: int = 0
    created_at: int = 0
    expires_at: int = 0

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> MemEntry:
        return cls(
            id=data.get("id", ""),
            mime=data.get("mime", ""),
            name=data.get("name", ""),
            size=data.get("size", 0),
            created_at=data.get("created_at", 0),
            expires_at=data.get("expires_at", 0),
        )


@dataclass
class StorageEntry:
    name: str
    path: str
    dir: bool = False
    size: int = 0
    mtime: int = 0

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> StorageEntry:
        return cls(
            name=data.get("name", ""),
            path=data.get("path", ""),
            dir=bool(data.get("dir", False)),
            size=data.get("size", 0),
            mtime=data.get("mtime", 0),
        )
