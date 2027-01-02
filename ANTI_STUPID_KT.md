# ANTI_STUPID_KT.md

LLM-executable rules for Kotlin/Android code in this repo. Plain imperative constraints; check every rule against your diff before finishing.

## 0. Mandatory Gates
- `kt_verify_honest`: no local Android SDK/JDK/Gradle on this machine — manually verify imports, Kotlin types, nullability, `Build.VERSION.SDK_INT` guards (`minSdk = 24`), XML/resources, and ProGuard `-keep` rules. State clearly that CI will verify `lint` / `test` / APK build.
- `self_audit`: verify your diff passes every rule below before replying.

## 1. Scope, Contracts & Reuse
- `no_speculative_code`: implement only what was asked. No unused interfaces, single-use wrappers, dead fallbacks, or `TODO`/placeholder stubs. Add tiny `internal` interfaces only for unit-testing Android deps.
- `no_extra_deps`: Android built-ins only (`org.json`, `HttpURLConnection`, Coroutines, AndroidX, Compose). Never add OkHttp, Retrofit, Gson, Moshi, Ktor, Hilt, Dagger, or Koin.
- `reuse_not_duplicate`: search first; reuse shared helpers (`readStreamBoundedBytes`, `queryDisplayName`, `parseGestureJson`, `parseActionArgsJson`, `backgroundThreadFactory`, `setClipboardText`, `sha256Hex`, `dp()`, `CardRenderer.resolveOutputFormat()`). Never copy logic across two files.
- `cross_lang_contract`: when changing JSON keys, formats, mime types, error codes, or RPC arg order, grep `app/src/main/python/` and `tests/python/` in the same task.
- `keep_proguard`: keep `HostBridge` and `PythonHost` `-keep` entries in `app/proguard-rules.pro`.
- `never_touch_theme`: never rename, delete, or restyle SwiftSlate theme/prompt tokens (`Theme.kt`, `PromptStyle.kt`, `PromptCardBuilder.kt`, etc.) unless explicitly requested.
- `never_rename_key_alias`: never rename `KeyCipher.KEY_ALIAS` (`"typeslate_secure_key"`).
- `feature_removal_audit`: when dropping/replacing a feature, audit orphaned callers, tests, prefs warm-ups, and `strings.xml` across all locales; report and ask before deleting.
- `file_size_cap`: target ~100–200 lines per file; split cohesive dialogs/helpers/executors into `ui/modules/`, `ui/settings/`, `ui/tasks/`, `service/assistant/`.

## 2. Kotlin & Android Idioms
- `when_and_maps`: replace 3+ exact-key `if/else if` chains with `when` or top-level `mapOf`/`setOf`. Keep branches flat; do not over-abstract binary `if/else`.
- `no_bang_bang`: never use `!!` in production code. Trust non-null Kotlin types; omit redundant `?.` / `?: ""` on already non-null values.
- `json_falsy_safety`: check `spec.has(k) && !spec.isNull(k)` for optional JSON numbers/booleans where `0` or `false` is meaningful. Never treat `0` as missing.
- `codec_and_format_honesty`: validate format/enum strings explicitly (`when` / `resolveOutputFormat()`). Skip quality-retry loops for lossless formats (`Bitmap.CompressFormat.PNG`). Never silently label JPEG bytes as `image/png`.
- `min_sdk_24`: guard API 25+ calls explicitly with `Build.VERSION.SDK_INT` (e.g., `WEBP_LOSSY` API 30+, `RECEIVER_EXPORTED` API 33+, `isForceDarkAllowed` API 29+).
- `resource_disposal`: wrap streams/cursors in `.use { }`. Recycle `Bitmap` and `AccessibilityNodeInfo` (`safeRecycle()` / `recycleIfUnowned()`) strictly in `finally`.
- `early_return`: use guard clauses (`?: return ...`) instead of deep nesting.

## 3. Threading, Lifecycle & ANR Safety
- `main_thread_clean`: never run `prefs.all`, JSON parsing, disk I/O, cron math, `Settings.Secure`, `rootInActiveWindow` IPC, clipboard restore IPC, or Python calls on `AccessibilityService` callbacks, `BroadcastReceiver.onReceive()`, or Compose UI handlers.
- `no_run_blocking_on_rpc`: never call `runBlocking` on the RPC path (`PythonSessionBridge`, `HostBridgeDispatcher`, `PyRpcChannel`).
- `readiness_gate`: early-return on Accessibility events/listeners until `serviceEventsReady` / `app.isRuntimeReady` is `true`. Never auto-spawn `TYPE_ACCESSIBILITY_OVERLAY` in `onServiceConnected()`.
- `lock_free_hot_paths`: read `@Volatile` immutable snapshots on hot paths. Never hold locks (`ModuleRuntime.stateLock`, `ScreenBridge.lock`) across disk I/O or main-thread teardown.
- `rethrow_cancellation`: always `catch (e: CancellationException) { throw e }` before catching `Exception` inside coroutines.
- `bounded_executors`: never use `Executors.newCachedThreadPool` or unbounded raw threads. Release overlap guards if submission throws `RejectedExecutionException`.
- `go_async_safety`: reuse `ReiApp.submitReceiverWork()` / `createGuardedFinish()` (`AtomicBoolean`, under ~10s ANR limit).
- `lifecycle_hygiene`: set `isDestroyed = true` at the top of `onDestroy()`. Reset readiness and unregister conditional receivers/callbacks in `onUnbind()`.
- `bounded_loops`: bound cron/search loops by elapsed-time deadline as well as iteration count.

## 4. Security, RAM & Error Handling
- `security_in_kotlin`: enforce Global Pause, App Allowlist, `isPassword` blocking/redaction, and opt-in `SEND` strictly in Kotlin (`HostBridge.kt`), never in Python.
- `ram_only`: keep temp media, dumps, logs, and pending results in RAM (`MemStore`, `LogBuffer`, `DumpBuffer`), never `cacheDir`.
- `no_sensitive_logs`: never log user text, transcripts, API keys, screenshots, or bearer tokens.
- `specific_catches`: catch specific exceptions (`SecurityException`, `IOException`, `JSONException`) before generic fallbacks. Always guard `SharedPreferences` reads on Accessibility paths with `try/catch`.
- `backup_invariants`: never write plaintext backups to disk; verify AES-GCM tag before committing; force Global Pause ON after restore.

## 5. Post-Edit Checklist (all must be TRUE)
- [ ] Imports, types, nullability, and `minSdk = 24` guards manually verified (and no `!!` added)
- [ ] No disk I/O, `prefs.all`, JSON parsing, IPC, `runBlocking`, or Python calls on main/RPC threads
- [ ] `CancellationException` rethrown before broad `catch` in coroutines
- [ ] `Bitmap`, `AccessibilityNodeInfo`, streams, and receivers properly disposed/unregistered
- [ ] Cross-language JSON/format/mime/RPC contracts checked against `app/src/main/python/` and `tests/python/`
- [ ] Existing helpers reused; no duplicated logic, speculative code, or new external dependencies
- [ ] Security invariants (Pause, Allowlist, `isPassword`, RAM-only, no sensitive logs) intact
