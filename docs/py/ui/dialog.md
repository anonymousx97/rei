# Dialogs (`sdk.dialog`)

Source: [`app/src/main/python/sdk/dialog.py`](../../../app/src/main/python/sdk/dialog.py), [`app/src/main/java/com/anonymousx97/rei/service/PromptStyle.kt`](../../../app/src/main/java/com/anonymousx97/rei/service/PromptStyle.kt)

Blocking monochrome SwiftSlate confirmation prompt (up to 3 buttons) routed through `MediaImeService` (docked/two-pane/floating) with `PromptOverlay` fallback.

## `DialogButton`

Frozen dataclass describing a button rendered in `show_dialog()`.

```python
@dataclass(frozen=True)
class DialogButton:
    label: str             # max 24 chars
    id: str | None = None  # defaults to "btn_<index>"
    primary: bool = False  # True -> solid primary fill pill (rightmost / thumb position)

btn = sdk.DialogButton("Send", id="allow", primary=True)
```

## `show_dialog`

Displays the prompt and suspends until a button is tapped, dismissed, paused, or timed out. Returns the chosen button ID, JSON `{"choice": ..., "text": ...}` when `editable=True` (UI stays read-only and preserves `body`), or `None`.

```python
# Minimal alert (default single OK button)
async def show_dialog(
    title: str,       # max 100 chars
    body: str = "",   # max 2000 chars
) -> str | None:      # "ok" | None
    choice = await sdk.show_dialog("Reminder", "Build finished.")


# Full confirmation dialog with optional header/footer slots and IME routing
async def show_dialog(
    title: str,                                                        # max 100 chars
    body: str = "",                                                    # max 2000 chars
    *,
    subtitle: str | None = None,                                       # max 80 chars; fallback slot label
    details: str | None = None,                                        # max 180 chars; quote strip above body
    header: dict[str, Any] | None = _UNSET,                            # {"icon": "app"|None (<=32), "text": str (<=40), "label": str (<=80)}; unset=omitted; None=hide
    footer: dict[str, Any] | None = _UNSET,                            # same keys; unset & no header -> auto footer from title/subtitle; None=hide
    via: str = "auto",                                                 # "auto" (IME docked, overlay floating) | "ime" | "overlay"
    buttons: list[DialogButton | tuple[str, str] | str] | None = None, # max 3; tuple is (label, id); default [OK]
    timeout_ms: int = 30_000,                                          # Kotlin clamps to 1_000..120_000 ms (Kotlin default 60_000)
    cancelable: bool = True,                                           # True -> allow back/outside dismiss
    editable: bool = False,                                            # True -> returns JSON {"choice":"<id>","text":"<body>"}
) -> str | None:
    choice = await sdk.show_dialog(
        "py",
        "print('hi')",
        subtitle="WhatsApp",
        details="Replying to Alice: run this?",
        header={"icon": "app", "text": "py", "label": "WhatsApp"},
        footer=None,
        via="ime",
        buttons=[
            sdk.DialogButton("Reject", id="reject"),
            sdk.DialogButton("Insert", id="insert"),
            sdk.DialogButton("Send", id="allow", primary=True),
        ],
        timeout_ms=60_000,
        cancelable=True,
        editable=False,
    )
```

## `default_confirm_send`

Shared `Reject` / `Insert` / `Send` confirmation prompt invoked by Kotlin (`AppAdapterHost.confirmSend`) and app adapters (e.g. `com.whatsapp.py`). Forces `via="ime", editable=False`.

```python
async def default_confirm_send(
    trigger: str,                            # bare command name
    text: str,                               # proposed message body
    chat_label: str,                         # target chat/window label
    reply_json: dict[str, Any] | str | None = None,  # quoted reply dict or JSON string
    *,
    default_subtitle: str | None = None,     # fallback when chat_label is blank
    timeout_ms: int = 30_000,                # Kotlin clamps to 1_000..120_000 ms
) -> str:                                    # JSON '{"choice":"allow"|"insert"|"reject","text":"..."}'
    raw = await sdk.dialog.default_confirm_send(
        "py",
        "Hello!",
        "Dev Group",
        reply_json={"sender": "Alice", "snippet": "say hi"},
        default_subtitle="WhatsApp",
        timeout_ms=60_000,
    )
```

## `parse_confirm_choice` & `format_reply_details`

Helpers that normalize raw dialog output to `{"choice", "text"}` JSON and format a quoted reply object into the standard `details` line.

```python
def parse_confirm_choice(
    raw: str | None,     # button id or JSON string; unknown values normalize to "reject"
    fallback_text: str,  # preserved when raw lacks "text"
) -> str:                # JSON '{"choice":"allow"|"insert"|"reject","text":"..."}'
    normalized = sdk.dialog.parse_confirm_choice('{"choice":"allow","text":"hi"}', "hi")

def format_reply_details(
    reply: dict[str, Any] | str | None,  # expects snippet/text and optional sender/from_user
) -> str | None:                         # "Replying to <sender>: <snippet[:120]>" | None
    line = sdk.dialog.format_reply_details({"sender": "Alice", "snippet": "Check PR"})
```
