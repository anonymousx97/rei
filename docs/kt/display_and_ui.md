# Display Pill, Toast, Logging & Jobs Summary (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt)

Lightweight status, toast, structured log forwarding, and job summary RPCs.

## `ctxDisplay` & `ctxDisplayHide`

Shows/updates or hides the pane-anchored floating pill owned by `sessionId` (falling back to one system `Toast` when **Display over other apps** is missing).

```kotlin
// RPC name: "ctxDisplay"
fun ctxDisplay(
    sessionId: String, // non-blank (else invalid_args)
    text: String,      // capped at 120 chars by FloatingPillOverlay
    current: Double,   // < 0 hides progress bar
    total: Double,     // > 0 enables determinate progress bar
): String {            // data: true | err: invalid_args
    bridge.ctxDisplay(sessionId, "Downloading...", 40.0, 100.0)
}

// RPC name: "ctxDisplayHide"
fun ctxDisplayHide(
    sessionId: String, // non-blank (also releases LeaseWatchdog entry)
): String {            // data: true | err: invalid_args
    bridge.ctxDisplayHide(sessionId)
}
```

## `toast`

Shows a short overlay toast (max 200 chars; blank strings ignored). Typically called via `call_nowait`.

```kotlin
// RPC name: "toast" (dispatcher returns true)
fun toast(
    message: String, // truncated to 200 chars
) {
    bridge.toast("Saved")
}
```

## `logRecord`

Appends a structured Python log entry into Kotlin's in-RAM `LogBuffer` (`verbose = true` feeds the retroactive Verbose buffer).

```kotlin
// RPC name: "logRecord" (dispatcher returns true)
fun logRecord(
    tag: String,     // trimmed, max 32 chars (default "Py")
    level: String,   // uppercased (default "INFO"; omitted from formatted msg when "INFO")
    message: String, // max 2000 chars
    verbose: Boolean,// true -> LogBuffer.logVerbose (default false)
    trace: String?,  // optional traceback stored via LogBuffer.logTrace
) {
    bridge.logRecord("my-plugin", "ERROR", "failed", false, tracebackString)
}
```

## `jobsSummary`

Sweeps expired sessions/RAM entries and returns a human-readable summary string of active jobs.

```kotlin
// RPC name: "jobsSummary"
fun jobsSummary(): String {  // data: summary String (e.g. "No active jobs")
    bridge.jobsSummary()
}
```
