# Rei API Documentation

Complete reference for Rei's Python 3.13 SDK (`docs/py/`), bundled WhatsApp adapter, and Kotlin `HostBridge` / `:python` RPC boundary (`docs/kt/`). All links point directly to the corresponding section or definition line range.

---

## Table of Contents

- [Python API (`docs/py/`)](#python-api-docspy)
  - [Core](#core)
  - [UI Surfaces](#ui-surfaces)
  - [Screen & Input](#screen--input)
  - [Media, Cards & Clipboard](#media-cards--clipboard)
  - [System & Runtime](#system--runtime)
  - [App Adapters](#app-adapters)
  - [Internals](#internals)
- [Kotlin Bridge & RPC (`docs/kt/`)](#kotlin-bridge--rpc-docskt)
- [Python ↔ Kotlin Bridge Map](#python--kotlin-bridge-map)
- [Plugin & Task Metadata Globals](#plugin--task-metadata-globals)
- [Security Invariants](#security-invariants)

---

## Python API (`docs/py/`)

### Core

| File | Sections, Classes & Methods |
| --- | --- |
| [`py/core/app.md`](py/core/app.md) | [`init`](py/core/app.md#L7-L17) · [`to_thread`](py/core/app.md#L19-L30) · [`App`](py/core/app.md#L32-L44) ([`session`](py/core/app.md#L38)) · [`Session`](py/core/app.md#L46-L100) ([`cmd`](py/core/app.md#L55), [`on`](py/core/app.md#L92)) |
| [`py/core/context.md`](py/core/context.md) | [`Context`](py/core/context.md#L7-L217) ([`get_flag_value`](py/core/context.md#L41), [`is_context_changed`](py/core/context.md#L48), [`is_same_chat`](py/core/context.md#L53), [`invoke`](py/core/context.md#L59), [`insert`](py/core/context.md#L71), [`send`](py/core/context.md#L80), [`notify`](py/core/context.md#L92), [`notify_context_changed`](py/core/context.md#L110), [`clear_input`](py/core/context.md#L121), [`set_text`](py/core/context.md#L125), [`paste`](py/core/context.md#L133), [`undo`](py/core/context.md#L141), [`fg`](py/core/context.md#L148), [`display`](py/core/context.md#L155), [`snapshot`](py/core/context.md#L163), [`read_messages`](py/core/context.md#L174), [`scroll`](py/core/context.md#L180), [`find_messages`](py/core/context.md#L188), [`find_message`](py/core/context.md#L201), [`reply_to`](py/core/context.md#L208)) · [`NotifyHandle`](py/core/context.md#L219-L234) ([`edit`](py/core/context.md#L227)) |
| [`py/core/types.md`](py/core/types.md) | [`Command`](py/core/types.md#L7-L29) ([`with_trigger`](py/core/types.md#L24)) · [`ContextMatch`](py/core/types.md#L31-L47) ([`from_raw`](py/core/types.md#L42)) · [`Bounds`](py/core/types.md#L49-L77) ([`is_valid`](py/core/types.md#L65), [`to_dict`](py/core/types.md#L68), [`from_dict`](py/core/types.md#L72)) · [`Chat`](py/core/types.md#L79-L119) ([`is_same`](py/core/types.md#L98), [`screenshot_photo`](py/core/types.md#L101), [`to_dict`](py/core/types.md#L107), [`from_dict`](py/core/types.md#L111)) · [`Message`](py/core/types.md#L121-L194) ([`get_flag_value`](py/core/types.md#L146), [`reply`](py/core/types.md#L152), [`insert`](py/core/types.md#L161), [`to_reply_dict`](py/core/types.md#L169), [`to_dict`](py/core/types.md#L172), [`from_reply_dict`](py/core/types.md#L176), [`from_dict`](py/core/types.md#L186)) · [`Event`](py/core/types.md#L196-L207) · [`MemEntry`](py/core/types.md#L209-L226) · [`StorageEntry`](py/core/types.md#L228-L244) |
| [`py/core/errors.md`](py/core/errors.md) | [`SdkError` & Subclasses](py/core/errors.md#L7-L53) · [`make_error`](py/core/errors.md#L60) · [`raise_for_error`](py/core/errors.md#L69) |

### UI Surfaces

| File | Sections, Classes & Methods |
| --- | --- |
| [`py/ui/overlay.md`](py/ui/overlay.md) | [`draw`](py/ui/overlay.md#L7-L79) · [`OverlayAction`](py/ui/overlay.md#L81-L122) ([`dismiss`](py/ui/overlay.md#L88), [`commit_media`](py/ui/overlay.md#L92), [`copy_text`](py/ui/overlay.md#L102), [`insert_text`](py/ui/overlay.md#L110), [`toast`](py/ui/overlay.md#L118)) · [`OverlayHandle`](py/ui/overlay.md#L124-L150) ([`update`](py/ui/overlay.md#L132), [`wait`](py/ui/overlay.md#L139), [`dismiss`](py/ui/overlay.md#L145)) · [`can_draw`](py/ui/overlay.md#L157) · [`dismiss`](py/ui/overlay.md#L161) · [`clear_callbacks`](py/ui/overlay.md#L172) · [`clear_owner_callbacks`](py/ui/overlay.md#L177) · [`clear_module_callbacks`](py/ui/overlay.md#L180) · [`dispatch_callback`](py/ui/overlay.md#L184) |
| [`py/ui/dialog.md`](py/ui/dialog.md) | [`DialogButton`](py/ui/dialog.md#L7-L19) · [`show_dialog`](py/ui/dialog.md#L21-L66) · [`default_confirm_send`](py/ui/dialog.md#L68-L90) · [`parse_confirm_choice`](py/ui/dialog.md#L97) · [`format_reply_details`](py/ui/dialog.md#L103) |
| [`py/ui/notifications.md`](py/ui/notifications.md) | [`NotificationButton`](py/ui/notifications.md#L7-L19) · [`show_notification`](py/ui/notifications.md#L21-L66) · [`NotificationHandle`](py/ui/notifications.md#L68-L95) ([`edit`](py/ui/notifications.md#L76), [`cancel`](py/ui/notifications.md#L93)) · [`clear_callbacks`](py/ui/notifications.md#L102) · [`clear_module_callbacks`](py/ui/notifications.md#L107) · [`dispatch_callback`](py/ui/notifications.md#L113) |
| [`py/ui/display.md`](py/ui/display.md) | [`DisplayHandle`](py/ui/display.md#L7-L38) ([`show`](py/ui/display.md#L22), [`progress`](py/ui/display.md#L28), [`hide`](py/ui/display.md#L36)) · [`toast`](py/ui/display.md#L40-L49) |

### Screen & Input

| File | Sections, Classes & Methods |
| --- | --- |
| [`py/screen/snapshot.md`](py/screen/snapshot.md) | [`snapshot`](py/screen/snapshot.md#L7-L22) · [`parse_snapshot`](py/screen/snapshot.md#L24-L33) · [`dump`](py/screen/snapshot.md#L35-L42) · [`find`](py/screen/snapshot.md#L44-L62) · [`wait_for`](py/screen/snapshot.md#L64-L75) · [`Snapshot`](py/screen/snapshot.md#L77-L89) · [`Node`](py/screen/snapshot.md#L91-L141) ([`from_dict`](py/screen/snapshot.md#L124), [`has_action`](py/screen/snapshot.md#L127), [`click`](py/screen/snapshot.md#L133), [`scroll`](py/screen/snapshot.md#L136)) |
| [`py/screen/actions.md`](py/screen/actions.md) | [`ACTIONS`](py/screen/actions.md#L12) · [`GLOBAL`](py/screen/actions.md#L32) · [`node_action`](py/screen/actions.md#L50) · [`global_action`](py/screen/actions.md#L58) · [`gesture`](py/screen/actions.md#L69) · [`tap`](py/screen/actions.md#L75) · [`long_press`](py/screen/actions.md#L82) · [`swipe`](py/screen/actions.md#L89) · [`screenshot`](py/screen/actions.md#L99-L110) · [`sleep_ms`](py/screen/actions.md#L117) · [`sleep`](py/screen/actions.md#L122) |

### Media, Cards & Clipboard

| File | Sections, Classes & Methods |
| --- | --- |
| [`py/media/mem.md`](py/media/mem.md) | [`MemClient`](py/media/mem.md#L7-L47) ([`info`](py/media/mem.md#L14), [`list`](py/media/mem.md#L21), [`delete`](py/media/mem.md#L25), [`share_uri`](py/media/mem.md#L32), [`share`](py/media/mem.md#L40)) |
| [`py/media/render.md`](py/media/render.md) | [`mem.render_card`](py/media/render.md#L7-L48) · [`mem.render_layers`](py/media/render.md#L50-L100) |
| [`py/media/media.md`](py/media/media.md) | [`now_playing`](py/media/media.md#L7-L17) · [`commit_media`](py/media/media.md#L19-L37) · [`ClipboardClient`](py/media/media.md#L39-L55) ([`set`](py/media/media.md#L46), [`last`](py/media/media.md#L53)) |

### System & Runtime

| File | Sections, Classes & Methods |
| --- | --- |
| [`py/system/device.md`](py/system/device.md) | [`DeviceClient`](py/system/device.md#L7-L98) ([`get_volume`](py/system/device.md#L14), [`set_volume`](py/system/device.md#L20), [`get_ringer_mode`](py/system/device.md#L28), [`set_ringer_mode`](py/system/device.md#L31), [`get_dnd`](py/system/device.md#L38), [`set_dnd`](py/system/device.md#L41), [`get_brightness`](py/system/device.md#L48), [`set_brightness`](py/system/device.md#L51), [`get_auto_brightness`](py/system/device.md#L57), [`set_auto_brightness`](py/system/device.md#L60), [`get_screen_timeout`](py/system/device.md#L67), [`set_screen_timeout`](py/system/device.md#L70), [`get_auto_rotate`](py/system/device.md#L76), [`set_auto_rotate`](py/system/device.md#L79), [`set_flashlight`](py/system/device.md#L86), [`get_battery`](py/system/device.md#L93), [`get_network`](py/system/device.md#L96)) |
| [`py/system/storage.md`](py/system/storage.md) | [`StorageClient`](py/system/storage.md#L7-L44) ([`list`](py/system/storage.md#L14), [`resolve`](py/system/storage.md#L22), [`read_mem`](py/system/storage.md#L30), [`write_media`](py/system/storage.md#L38)) |
| [`py/system/jobs.md`](py/system/jobs.md) | [`JobInfo`](py/system/jobs.md#L7-L29) · [`JobsClient`](py/system/jobs.md#L31-L101) ([`schedule`](py/system/jobs.md#L38), [`run`](py/system/jobs.md#L80), [`list`](py/system/jobs.md#L89), [`cancel`](py/system/jobs.md#L93), [`pause`](py/system/jobs.md#L96), [`resume`](py/system/jobs.md#L99)) · [`jobs_summary`](py/system/jobs.md#L103-L110) |
| [`py/system/env.md`](py/system/env.md) | [`_EnvNamespace`](py/system/env.md#L7-L25) ([`get`](py/system/env.md#L14), [`keys`](py/system/env.md#L23)) |
| [`py/system/log.md`](py/system/log.md) | [`log`](py/system/log.md#L7-L21) · [`install`](py/system/log.md#L28) · [`get_logger`](py/system/log.md#L31) |
| [`py/system/deps.md`](py/system/deps.md) | [`install_reqs`](py/system/deps.md#L12) · [`preview_reqs`](py/system/deps.md#L19) · [`install_reqs_json`](py/system/deps.md#L31) · [`preview_reqs_json`](py/system/deps.md#L37) |

### App Adapters

| File | Sections, Classes & Methods |
| --- | --- |
| [`py/adapters/com.whatsapp.md`](py/adapters/com.whatsapp.md) | [`extract_context`](py/adapters/com.whatsapp.md#L7-L16) · [`confirm_send`](py/adapters/com.whatsapp.md#L18-L30) · [`before_send`](py/adapters/com.whatsapp.md#L32-L39) · [`click_send`](py/adapters/com.whatsapp.md#L41-L53) · [`before_insert`](py/adapters/com.whatsapp.md#L55-L67) · [`WhatsAppContext`](py/adapters/com.whatsapp.md#L69-L123) ([`read_messages`](py/adapters/com.whatsapp.md#L76), [`scroll`](py/adapters/com.whatsapp.md#L83), [`find_messages`](py/adapters/com.whatsapp.md#L92), [`find_message`](py/adapters/com.whatsapp.md#L106), [`reply_to`](py/adapters/com.whatsapp.md#L114)) |

### Internals

| File | Sections, Classes & Methods |
| --- | --- |
| [`py/internal/dispatcher.md`](py/internal/dispatcher.md) | [`CommandEntry`](py/internal/dispatcher.md#L13) · [`EventEntry`](py/internal/dispatcher.md#L27) · [`registration_scope`](py/internal/dispatcher.md#L40) · [`current_registration_target`](py/internal/dispatcher.md#L47) · [`clear_all`](py/internal/dispatcher.md#L50) · [`clear_module`](py/internal/dispatcher.md#L53) · [`module_ids_for_bucket`](py/internal/dispatcher.md#L56) · [`register_command`](py/internal/dispatcher.md#L59) · [`register_event`](py/internal/dispatcher.md#L77) · [`build_index`](py/internal/dispatcher.md#L86) · [`dispatch_command`](py/internal/dispatcher.md#L97) · [`dispatch_event`](py/internal/dispatcher.md#L103) |
| [`py/internal/loader.md`](py/internal/loader.md) | [`read_meta`](py/internal/loader.md#L12) · [`read_meta_json`](py/internal/loader.md#L17) · [`reload_all`](py/internal/loader.md#L28) · [`reload_scope`](py/internal/loader.md#L33) · [`get_error_trace`](py/internal/loader.md#L45) · [`get_adapter_error`](py/internal/loader.md#L50) · [`get_context_class`](py/internal/loader.md#L55) · [`call_adapter`](py/internal/loader.md#L60) · [`run_task`](py/internal/loader.md#L73) |
| [`py/internal/state.md`](py/internal/state.md) | [`CallScope`](py/internal/state.md#L7-L22) · [`LeasedHandle`](py/internal/state.md#L24-L43) · [`configure`](py/internal/state.md#L50) · [`set_loop`](py/internal/state.md#L53) · [`set_paused`](py/internal/state.md#L56) · [`is_paused_cached`](py/internal/state.md#L59) · [`is_paused`](py/internal/state.md#L62) · [`wait_for_pause`](py/internal/state.md#L65) · [`get_bridge`](py/internal/state.md#L71) · [`get_root_dir`](py/internal/state.md#L72) · [`get_scope`](py/internal/state.md#L73) · [`use_scope`](py/internal/state.md#L82) · [`invoke_nowait`](py/internal/state.md#L90) · [`call_raw`](py/internal/state.md#L96) · [`invoke`](py/internal/state.md#L103) · [`format_error_json`](py/internal/state.md#L111) |
| [`py/internal/rei_rpc.md`](py/internal/rei_rpc.md) | [`RpcBridge`](py/internal/rei_rpc.md#L7-L50) ([`call_nowait`](py/internal/rei_rpc.md#L16), [`call_bool`](py/internal/rei_rpc.md#L19), [`call`](py/internal/rei_rpc.md#L27)) · [`serve`](py/internal/rei_rpc.md#L57) · [`stop`](py/internal/rei_rpc.md#L64) |

---

## Kotlin Bridge & RPC (`docs/kt/`)

Covers all **54** `HostBridge` RPC methods (with `*Suspend` fast-paths noted), `PythonHost` callbacks read directly by `rei_rpc.py`, and the `:python` JSON-line wire protocol.

| File | Methods |
| --- | --- |
| [`kt/status.md`](kt/status.md) | [`isPaused`](kt/status.md#L13) · [`isContextChanged`](kt/status.md#L24) · [`isPackageAllowed`](kt/status.md#L37) |
| [`kt/screen.md`](kt/screen.md) | [`snapshot`](kt/screen.md#L13) · [`nodeAction`](kt/screen.md#L33) · [`clearRefs`](kt/screen.md#L51) · [`globalAction`](kt/screen.md#L64) · [`gesture`](kt/screen.md#L78) · [`screenshot`](kt/screen.md#L93) · [`dumpScreen`](kt/screen.md#L108) |
| [`kt/mem.md`](kt/mem.md) | [`memInfo`](kt/mem.md#L13) · [`memList`](kt/mem.md#L20) · [`memDelete`](kt/mem.md#L25) · [`memShareUri`](kt/mem.md#L38) · [`memShareIntent`](kt/mem.md#L47) |
| [`kt/render.md`](kt/render.md) | [`memRenderCard`](kt/render.md#L7-L48) (preset & multi-layer Canvas spec) |
| [`kt/media_ime.md`](kt/media_ime.md) | [`nowPlaying`](kt/media_ime.md#L13) · [`imeCommitMedia`](kt/media_ime.md#L28) / [`imeCommitMediaSuspend`](kt/media_ime.md#L39) · [`clipboardSet`](kt/media_ime.md#L56) / [`clipboardSetSuspend`](kt/media_ime.md#L64) · [`clipboardLast`](kt/media_ime.md#L73) |
| [`kt/storage.md`](kt/storage.md) | [`storageList`](kt/storage.md#L13) · [`storageResolve`](kt/storage.md#L27) · [`storageReadMem`](kt/storage.md#L41) · [`storageWriteMedia`](kt/storage.md#L56) |
| [`kt/ctx_actions.md`](kt/ctx_actions.md) | [`ctxIsSameChat`](kt/ctx_actions.md#L13) · [`ctxInsert`](kt/ctx_actions.md#L27) / [`ctxInsertSuspend`](kt/ctx_actions.md#L37) · [`ctxSend`](kt/ctx_actions.md#L54) / [`ctxSendSuspend`](kt/ctx_actions.md#L66) · [`ctxCommitSend`](kt/ctx_actions.md#L85) / [`ctxCommitSendSuspend`](kt/ctx_actions.md#L95) · [`ctxNotify`](kt/ctx_actions.md#L112) / [`ctxNotifySuspend`](kt/ctx_actions.md#L123) · [`ctxClearInput`](kt/ctx_actions.md#L141) · [`ctxSetText`](kt/ctx_actions.md#L146) · [`ctxPaste`](kt/ctx_actions.md#L156) · [`ctxUndo`](kt/ctx_actions.md#L166) · [`ctxFg`](kt/ctx_actions.md#L175) |
| [`kt/overlay.md`](kt/overlay.md) | [`overlayDraw`](kt/overlay.md#L13) · [`overlayDismiss`](kt/overlay.md#L39) · [`overlayCanDraw`](kt/overlay.md#L46) · [`leasePing`](kt/overlay.md#L51) |
| [`kt/dialog.md`](kt/dialog.md) | [`showDialog`](kt/dialog.md#L13) / [`showDialogSuspend`](kt/dialog.md#L30) |
| [`kt/notifications.md`](kt/notifications.md) | [`showNotification`](kt/notifications.md#L13) · [`cancelNotification`](kt/notifications.md#L37) |
| [`kt/display_and_ui.md`](kt/display_and_ui.md) | [`ctxDisplay`](kt/display_and_ui.md#L13) · [`ctxDisplayHide`](kt/display_and_ui.md#L23) · [`toast`](kt/display_and_ui.md#L36) · [`logRecord`](kt/display_and_ui.md#L49) · [`jobsSummary`](kt/display_and_ui.md#L66) |
| [`kt/jobs.md`](kt/jobs.md) | [`jobSchedule`](kt/jobs.md#L13) · [`jobRunNow`](kt/jobs.md#L40) · [`jobList`](kt/jobs.md#L56) · [`jobCancel`](kt/jobs.md#L61) · [`jobSetPaused`](kt/jobs.md#L68) |
| [`kt/device.md`](kt/device.md) | [`deviceControl`](kt/device.md#L7-L62) (all 17 actions & arg schemas) |
| [`kt/env.md`](kt/env.md) | [`envGet`](kt/env.md#L13) · [`envKeys`](kt/env.md#L27) |
| [`kt/worker_host.md`](kt/worker_host.md) | [`PythonHost`](kt/worker_host.md#L7-L50) ([`setLogSinkForRpc`](kt/worker_host.md#L16), [`bootstrapSdkForRpc`](kt/worker_host.md#L23), [`reloadSdkForRpc`](kt/worker_host.md#L31), [`isUsingFallbackSdk`](kt/worker_host.md#L39), [`evalReplJson`](kt/worker_host.md#L44)) · [Wire Frame Format](kt/worker_host.md#L52-L88) |

---

## Python ↔ Kotlin Bridge Map

| Area | Python Doc | Kotlin Doc |
| --- | --- | --- |
| Status checks | [`py/core/context.md`](py/core/context.md) · [`py/internal/state.md`](py/internal/state.md) | [`kt/status.md`](kt/status.md) |
| Screen, nodes & input | [`py/screen/snapshot.md`](py/screen/snapshot.md) · [`py/screen/actions.md`](py/screen/actions.md) | [`kt/screen.md`](kt/screen.md) |
| RAM media CRUD & share | [`py/media/mem.md`](py/media/mem.md) | [`kt/mem.md`](kt/mem.md) |
| Card / layer Canvas rendering | [`py/media/render.md`](py/media/render.md) | [`kt/render.md`](kt/render.md) |
| Now playing, stickers & clipboard | [`py/media/media.md`](py/media/media.md) | [`kt/media_ime.md`](kt/media_ime.md) |
| Confined external storage | [`py/system/storage.md`](py/system/storage.md) | [`kt/storage.md`](kt/storage.md) |
| Bound session composer & send | [`py/core/context.md`](py/core/context.md) · [`py/adapters/com.whatsapp.md`](py/adapters/com.whatsapp.md) | [`kt/ctx_actions.md`](kt/ctx_actions.md) |
| Custom overlays & leases | [`py/ui/overlay.md`](py/ui/overlay.md) | [`kt/overlay.md`](kt/overlay.md) |
| Confirmation dialogs | [`py/ui/dialog.md`](py/ui/dialog.md) | [`kt/dialog.md`](kt/dialog.md) |
| Custom notifications | [`py/ui/notifications.md`](py/ui/notifications.md) | [`kt/notifications.md`](kt/notifications.md) |
| Display pill, toast, log & summary | [`py/ui/display.md`](py/ui/display.md) · [`py/system/log.md`](py/system/log.md) | [`kt/display_and_ui.md`](kt/display_and_ui.md) |
| Jobs & AlarmManager tasks | [`py/system/jobs.md`](py/system/jobs.md) | [`kt/jobs.md`](kt/jobs.md) |
| Device controls | [`py/system/device.md`](py/system/device.md) | [`kt/device.md`](kt/device.md) |
| Encrypted env vars | [`py/system/env.md`](py/system/env.md) | [`kt/env.md`](kt/env.md) |
| Worker RPC & bootstrap | [`py/internal/rei_rpc.md`](py/internal/rei_rpc.md) · [`py/internal/loader.md`](py/internal/loader.md) · [`py/internal/dispatcher.md`](py/internal/dispatcher.md) | [`kt/worker_host.md`](kt/worker_host.md) |

---

## Plugin & Task Metadata Globals

Parsed safely via `ast.literal_eval` in [`sdk/loader.py`](../app/src/main/python/sdk/loader.py) without executing module code (files > **2 MB** or containing null bytes are rejected).

| Global | Type | Default | Rules / Limits |
| --- | --- | --- | --- |
| `ID` | `str` | filename stem | `^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$`, no `..` |
| `NAME` | `str` | `ID` | Max 80 chars |
| `VERSION` | `str` | `"1.0.0"` | Max 32 chars |
| `AUTHOR` | `str` | `""` | Max 80 chars |
| `DESCRIPTION` | `str` | `""` | Max 300 chars |
| `ENABLED` | `bool` | `True` | `False` skips loading the module |
| `APPS` | `list[str]` | `[]` | Valid Android package names, max 100 (can only narrow the global Allowlist) |
| `TRIGGERS` | `list[str]` | `[]` | Non-alphanumeric prefixes (1–32 chars, no spaces), max 8 |
| `COMMANDS` | `list[str]` | `[]` | `^[A-Za-z0-9_-]{1,48}$`, max 50 |
| `REQS` | `list[str]` | `[]` | Pure-Python PyPI specs (`pkg`, `pkg==ver`, `pkg>=ver`), max 50 |
| `ENV` | `list[str]` | `[]` | `^[A-Za-z_][A-Za-z0-9_.-]{0,63}$`, max 64 (shown in the Env dialog) |
| `SCHEDULE` | `str \| dict` | `None` | 5-field cron string or `{"every"|"after"|"at"|"cron": ...}` (tasks/) |
| `EVENTS` | `list[str]` | `[]` | Task event names (max 32; see [`py/system/jobs.md`](py/system/jobs.md)) |
| `ON_LAUNCH` | `list[str]` | `[]` | Package names triggering `main(event="on_launch", package=...)`, max 50 |
| `ON_LEAVE` | `list[str]` | `[]` | Package names triggering `main(event="on_leave", package=...)`, max 50 |
| `ALLOW_MULTIPLE` | `bool` | `False` | `False` skips overlapping runs of the same `job_id` |

---

## Security Invariants

- All safety checks run in **Kotlin (`HostBridge.kt`)**, never inside Python scripts: Global Pause, App Allowlist, `isPassword` redaction/blocking, and opt-in/verified `ctxSend`.
- `HostBridge` and `PythonHost` must stay `-keep` in [`app/proguard-rules.pro`](../app/proguard-rules.pro).
- Temporary media, dumps, logs, and pending payloads remain strictly in RAM (never `cacheDir`).
- `rei_rpc.py` stays outside `filesDir/python/sdk/` so custom SDK edits cannot break IPC or fallback.
