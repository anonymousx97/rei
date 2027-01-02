# Contributing to Rei

Thanks for contributing to **Rei**!

Rei is an offline-first, sandboxed **Python 3.13** Accessibility bot for Android (fork of [SwiftSlate](https://github.com/Musheer360/SwiftSlate) by Musheer Alam, rebuilt around Chaquopy `17.2.0` for `arm64-v8a`).

## Project Philosophy

- **Offline-first & private** — No AI SDKs, API keys, or telemetry. `INTERNET` is declared strictly for the optional loopback-only Dev Mode server (`127.0.0.1`, default `OFF`, 256-bit bearer token).
- **Minimal dependencies** — Use Android built-ins (`org.json`, `HttpURLConnection`, Coroutines, AndroidX, Compose). Do not add OkHttp, Retrofit, Gson, Moshi, Ktor, Hilt, Dagger, Koin, or extra helper frameworks.
- **`minSdk = 24` compatibility** — Guard newer Android APIs explicitly with `Build.VERSION.SDK_INT` checks.
- **Security invariants in Kotlin** — Global Pause, App Allowlist, `isPassword` blocking/redaction, and opt-in `Allow Auto-Send` are enforced in Kotlin (`HostBridge.kt`), never inside Python scripts.
- **RAM-only temporary state** — Dumps, logs, `MemStore` media, and pending session payloads live strictly in RAM (never `cacheDir`).

## Development & Testing

Clone this repository and open it in Android Studio (with JDK 21 and Python 3.13) or rely on **GitHub Actions** CI:

```bash
# Python lint (mandatory whenever Python code is touched; uses ruff.toml, Python 3.13)
ruff check app/src/main/python

# Python SDK, built-ins, and adapter tests
python -m pytest tests/python -v

# Android build / preview APK (requires Android SDK + JDK 21)
./gradlew assemblePreview
```

GitHub Actions automatically runs:
- **`lint`**, **`test`** (JUnit/Robolectric), and **`python-test`** (`pytest tests/python -v`) on pull requests, `version.txt` updates on `main`, and `v*` tags
- **`preview-apk`** — uploads a debug-signed, side-by-side `Rei Preview` APK artifact (`com.anonymousx97.rei.preview`) on pull requests so you can test changes without overwriting a stable install
- **`build` / `release`** — when `version.txt` is updated on `main` or a `v*` tag is pushed, builds the signed release APK with a `.sha256` checksum, build provenance attestation, and GitHub Release

A real Android device is recommended for testing Accessibility, Quick Settings tiles, Media IME stickers, and app adapters.

## What You Can Contribute

| Area | Details |
| --- | --- |
| **App adapters** | New or updated editable adapters in `app/src/main/python/adapters/<pkg>.py` (see [`docs/py/adapters/com.whatsapp.md`](docs/py/adapters/com.whatsapp.md)) |
| **Python SDK & built-ins** | Improvements under `app/src/main/python/sdk/` and `app/src/main/python/builtins/` (see [`docs/README.md`](docs/README.md)) |
| **Tasks & scheduler** | Reliability/trigger improvements in `task/` and `service/assistant/TaskEventBridge.kt` |
| **Bug fixes** | Accessibility event handling, threading/ANR safety, composer/reply edge cases |
| **Tests** | JUnit/Robolectric tests in `app/src/test/` and `pytest` tests in `tests/python/` |
| **UI & docs** | Material 3 AMOLED dark/light polish, plugin docs, and translations in `app/src/main/res/values-XX/strings.xml` |

## Architecture Overview

```text
app/src/main/java/com/anonymousx97/rei/
  py/         → PythonHost (CPython 3.13 lifecycle, SDK bootstrap/fallback, REPL)
                & HostBridge (Kotlin guardrail gateway)
  module/     → Plugin/adapter/task metadata parsing, SAF provider, runtime state
  task/       → TaskStore (tasks.xml), AlarmManager scheduler, executor, receiver
  service/    → AssistantService, ScreenBridge, QS tiles, overlays, media IME/listener,
                plus assistant/ helpers and session/ runners
  session/    → AppAdapterHost, ChatFingerprint, SessionManager, notifications
  backup/     → Password-protected streaming AES-256-GCM .json.aes backup/restore
  manager/    → CommandManager, SecurityGuard, RamPolicy, LogBuffer, DumpBuffer, StatsManager
  mem/        → MemStore, InMemoryFileProvider, ShareReceiverActivity
  storage/    → ConfinedStorage (traversal & app-private directory blocking)
  device/     → DeviceController (volume, ringer, DND, brightness, torch, network, battery)
  dev/        → Optional loopback DevModeServer (127.0.0.1:47832)
  ui/         → Compose screens (Dashboard, Commands, Plugins, Tasks, Console, Settings)

app/src/main/python/
  sdk/        → Python SDK (app, context, deps, device, dialog, dispatcher, jobs, media, screen, storage, ...)
  builtins/   → Bundled commands (ping, py, undo, copy, cut, paste, replace, dump, now)
  adapters/   → Editable per-app adapters (e.g., com.whatsapp.py)
```

Key engineering rules (see [`AGENTS.md`](AGENTS.md), [`ANTI_STUPID.md`](ANTI_STUPID.md), and [`ANTI_STUPID_KT.md`](ANTI_STUPID_KT.md) for the full lists):
- Run `ruff check app/src/main/python` whenever Python code is touched and ensure all rules in `ANTI_STUPID.md` / `ANTI_STUPID_KT.md` pass.
- Keep the main thread non-blocking (no disk I/O, `prefs.all` scans, JSON parsing, `rootInActiveWindow` IPC, or Python calls on `AccessibilityService` callbacks or UI handlers).
- Reuse existing helpers instead of duplicating logic.
- Never log user text, transcripts, screenshots, API keys, or bearer tokens.

## Submitting Issues & Pull Requests

- Report bugs, regressions, or feature ideas in the **Issues** tab.
- Open a pull request describing your change and how it was tested:
  1. Keep changes focused on one task.
  2. Add/update `tests/python/` or `app/src/test/` when changing behavior.
  3. Update [`docs/README.md`](docs/README.md) and the affected files under `docs/py/` or `docs/kt/` if plugin/SDK/adapter/bridge APIs change.
  4. Verify password fields, Global Pause, and App Allowlist invariants still hold.

## What Won't Be Merged

- Third-party networking, DI, or JSON bloat dependencies
- Telemetry, analytics, or unrequested outbound network access
- Changes that weaken Kotlin-enforced security invariants or break `minSdk = 24` without guards
- Temporary media, dumps, or logs written to disk (`cacheDir`)
