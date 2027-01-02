<div align="center">

<img src="playstore-icon.png" alt="Rei icon" width="96" />

# Rei

### Offline-first, sandboxed Python 3.13 Accessibility bot for Android with Magisk-style hot-loadable plugins

Fork of [SwiftSlate](https://github.com/Musheer360/SwiftSlate), rebuilt around an embedded **Python 3.13** runtime (**Chaquopy 17.2.0**, `arm64-v8a`).

</div>

---

## Key Features

- **Offline-first & private** — No AI SDKs, API keys, or telemetry. `INTERNET` is declared only for the optional **Dev Mode** loopback server (`127.0.0.1`, default `OFF`, bearer token).
- **Isolated Python 3.13 engine** — Chaquopy `17.2.0` (`arm64-v8a`) runs in a separate `:python` process over a full-duplex `asyncio` abstract Unix socket (`rei_rpc.py` ↔ Kotlin coroutines), with an editable async-first `sdk/` and automatic fallback to the APK-bundled copy.
- **Hot-loadable `.py` plugins & tasks** — Single-file plugins with metadata globals (`ID`, `NAME`, `APPS`, `TRIGGERS`, `COMMANDS`, `REQS`, `ENV`) plus reboot-safe `AlarmManager` tasks (`SCHEDULE`, `EVENTS`, `ON_LAUNCH`, `ON_LEAVE`). Edit in-app or via SAF under `python/`.
- **Editable app adapters** — Chat fingerprinting, reply handling, and Send-button lookup live in `adapters/<pkg>.py` (bundled: `com.whatsapp.py`).
- **RAM-first media & confined storage** — Temporary media, dumps, and logs stay strictly in RAM (never `cacheDir`), with `ACTION_SEND` intake, API 30+ screenshots, Canvas card rendering, `MediaImeService` sticker commits, custom `TYPE_APPLICATION_OVERLAY` UI, and path-confined storage.
- **Console, Dev Mode & Global Pause** — In-RAM logs (`500` normal + `2000` verbose/trace lines, retroactive **Verbose** toggle), `sdk.log` bridge, Soft/Hard `:python` restart, dumps viewer, optional loopback JSON bridge, and one-tap Dashboard / Quick Settings pause kill switch.

---

## App Tabs

| Tab | Purpose |
| --- | --- |
| **Dashboard** | Service status, Global Pause/Resume, allowlist count, and usage stats. |
| **Modules** | `Plugins`, `Built-ins`, and optional `Adapters` tabs with Commands Pause, Allowed Apps shortcut, reload, import/reset menu, and `+` FAB. |
| **Tasks** | Scheduled and event-driven Python tasks with Tasks Pause, reload, **Run**, **+ Add Trigger**, and `+` New Task FAB. |
| **Console** | RAM logs with retroactive **Verbose** toggle, filter chips, highlighted badges & trigger map, Soft/Hard `:python` restart, `Dumps` tab, `Copy`, and `Clear`. |
| **Settings** | Trigger prefix & closing trigger, App Allowlist, memory limits, Permissions (Storage Access, Media Keyboard, Display over other apps, Notification Access, Modify System Settings, DND), encrypted backup, Python deps, and Dev Mode. |

---

## Built-in Commands (default prefix `.`, closing trigger `$`)

| Command | Behavior |
| --- | --- |
| `.undo` | Toggle between the current and previous text in the same field. |
| `.copy` | Copy preceding text to the clipboard. |
| `.cut` | Cut preceding text to the clipboard. |
| `.paste` | Paste from the clipboard (via `ACTION_PASTE`, with internal fallback). |
| `.replace` | Replace preceding text with clipboard content. |
| `.ping` | Smoke-test trigger routing through Python (`pong! 👋`). |
| `.py` | Evaluate Python snippets via `.py [-s] <code>$`. |
| `.dump` | Save the current screen node tree into the RAM dump buffer. |
| `.now` | Insert now-playing info (`.now$`), card image (`.now -img$`), or `512×512` WebP sticker (`.now -stk$`). |

Built-ins always run before plugin triggers.

---

## Security Invariants (Enforced in Kotlin)

- **Global Pause** immediately halts event handling, active jobs, sleeps, gestures, screenshots, and writes.
- **Global App Allowlist** starts empty (explicit opt-in). Module `APPS` lists can only narrow it further.
- **`isPassword` blocking & redaction** prunes password subtrees, strips password text (`"[REDACTED]"` with no `ref`), and blocks gestures/writes on password fields.
- **Guarded `send()`** — `ctx.send()` / `msg.reply()` defaults to `confirm=True` (monochrome `Reject` / `Insert` / `Send` prompt via `MediaImeService` with `PromptOverlay` fallback) and always re-verifies chat fingerprint, pause state, allowlist, `!isPassword`, and unchanged input in Kotlin before clicking Send.
- **RAM-only temporary state & encrypted backups** — Dumps, logs, traces, temporary media, and pending payloads live in RAM only. Local prefs (`dev_mode.xml`, `module_overrides.xml`, `module_runtime.xml`, `module_env.xml`, `tasks.xml`), `noBackupFilesDir/backup_tmp/`, and `python/` are excluded from Android backups. Manual exports use password-protected streaming `AES-256-GCM` `.json.aes` archives with zero plaintext on disk and Global Pause forced ON after restore.
- **No sensitive logging** — `LogBuffer` records only metadata/lifecycle tags and explicit `sdk.log` entries (never user text, transcripts, screenshots, API keys, or tokens).

---

## Documentation

See [**docs/README.md**](docs/README.md) for the complete API index with line-number links to:

- [**Python SDK & Adapters (`docs/py/`)**](docs/README.md#python-api-docspy) — `core`, `ui`, `screen`, `media`, `system`, `adapters/com.whatsapp`, and `internal`
- [**Kotlin Bridge & Worker RPC (`docs/kt/`)**](docs/README.md#kotlin-bridge--rpc-docskt) — all 54 `HostBridge` RPC methods, `PythonHost`, and the `:python` wire protocol

---

## Releases & Building

- **CI & releases:** GitHub Actions runs `lint`, `test`, and `pytest` automatically. Updating `version.txt` on `main` or pushing a `v*` tag builds and signs a release APK with `.sha256` checksum and SLSA attestation. Pull requests upload a side-by-side debug `Rei Preview` APK.
- **Requirements:** `minSdk = 24` (Android 7.0+), `arm64-v8a`. Accessibility screenshots, `MediaImeService` commits, and `MANAGE_EXTERNAL_STORAGE` require API 30+; shade dismissal and dynamic Material 3 colors require API 31+; `TYPE_APPLICATION_OVERLAY` requires API 26+ and **Display over other apps** (`ctx.display` falls back to system `Toast` when unavailable).
- **Known OS behavior:** Android 13+ requires **App info → ⋮ → Allow restricted settings** for sideloaded accessibility services. Exempt Rei from battery optimization on aggressive OEM ROMs.

### Tech Stack

- Kotlin, Jetpack Compose (Material 3), Coroutines, AndroidX
- Python 3.13 via Chaquopy `17.2.0` (`arm64-v8a`)
- Android platform APIs (`org.json`, `AccessibilityService`, `DocumentsProvider`, `ContentProvider`, `SharedPreferences`) with no heavy networking or DI libraries.

---

## License & Credits

Licensed under the **MIT License** — see [LICENSE](LICENSE).

Based on [**SwiftSlate**](https://github.com/Musheer360/SwiftSlate) by [**Musheer Alam**](https://github.com/Musheer360).
