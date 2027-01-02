# Bound Session Context Actions (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/py/HostBridgeDispatcher.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridgeDispatcher.kt), [`app/src/main/java/com/anonymousx97/rei/service/assistant/PythonSessionBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/service/assistant/PythonSessionBridge.kt)

All bound-session composer, insert, send, and deferred-notification methods. Every mutating method requires being **off the main thread** and has a `*Suspend` fast-path routed by `HostBridgeDispatcher.dispatchSuspend()`. Common error codes: `paused`, `main_thread`, `app_not_allowed`, `password_field`, `session_expired`, `input_changed`, `context_mismatch`, `reply_attach_failed`, `send_not_enabled`, `send_rejected`, `quota_exceeded`, `action_failed`.

## `ctxIsSameChat`

Compares the active screen fingerprint against `sessionId`. Returns `"MISMATCH"` while paused or if `sessionId` is blank.

```kotlin
// RPC name: "ctxIsSameChat"
fun ctxIsSameChat(
    moduleId: String?,
    sessionId: String,
): String {  // data: "STRONG" | "AMBIGUOUS" | "MISMATCH"
    bridge.ctxIsSameChat("hello", sessionId)
}
```

## `ctxInsert` / `ctxInsertSuspend`

Inserts text into the session's active composer field without sending.

```kotlin
// RPC name: "ctxInsert"
fun ctxInsert(
    moduleId: String?,
    sessionId: String,
    text: String,
    clearInput: Boolean,
    markDone: Boolean,
): String {  // data: true
    bridge.ctxInsert("hello", sessionId, "Hello!", false, true)
}

internal suspend fun ctxInsertSuspend(
    moduleId: String?,
    sessionId: String,
    text: String,
    clearInput: Boolean,
    markDone: Boolean,
): String {
    bridge.ctxInsertSuspend("hello", sessionId, "Hello!", false, true)
}
```

## `ctxSend` / `ctxSendSuspend`

Runs the guarded send flow (optional confirmation prompt, optional `before_insert` swipe-to-reply, `before_send`, write, `click_send`).

```kotlin
// RPC name: "ctxSend"
fun ctxSend(
    moduleId: String?,
    sessionId: String,
    text: String,
    clearInput: Boolean,
    markDone: Boolean,
    replyOverrideJson: String?, // optional JSON {"snippet", ["sender"], ["time"]}
    confirm: Boolean = true,    // true -> confirmation prompt; false -> auto-send directly (still gated in Kotlin)
): String {                     // data: true | err: send_rejected | ...
    bridge.ctxSend("hello", sessionId, "On it!", false, false, null, true)
}

internal suspend fun ctxSendSuspend(
    moduleId: String?,
    sessionId: String,
    text: String,
    clearInput: Boolean,
    markDone: Boolean,
    replyOverrideJson: String?,
    confirm: Boolean = true,
): String {
    bridge.ctxSendSuspend("hello", sessionId, "On it!", false, false, null, false)
}
```

## `ctxCommitSend` / `ctxCommitSendSuspend`

Final Kotlin-gated click on the adapter-located Send button `sendRef`. Re-verifies Global Pause, Allowlist, `STRONG` chat match, `!isPassword`, and unchanged `expectedText`.

```kotlin
// RPC name: "ctxCommitSend"
fun ctxCommitSend(
    ownerId: String,      // ref-bucket owner (blank -> DEFAULT_OWNER_ID)
    moduleId: String?,
    sessionId: String,    // non-blank (else invalid_args)
    sendRef: Int,         // > 0 (else invalid_args)
    expectedText: String, // input must still match before clicking Send
): String {               // data: true
    bridge.ctxCommitSend(ownerId, "hello", sessionId, sendRef, "On it!")
}

internal suspend fun ctxCommitSendSuspend(
    ownerId: String,
    moduleId: String?,
    sessionId: String,
    sendRef: Int,
    expectedText: String,
): String {
    bridge.ctxCommitSendSuspend(ownerId, "hello", sessionId, sendRef, "On it!")
}
```

## `ctxNotify` / `ctxNotifySuspend`

Saves RAM-only `text` to a deferred Insert/Copy notification (or edits `editId`). Only enforces `guardRuntime` when `clearInput = true`.

```kotlin
// RPC name: "ctxNotify"
fun ctxNotify(
    moduleId: String?,
    sessionId: String,
    text: String,
    clearInput: Boolean,
    markDone: Boolean,
    editId: String?,     // existing deferred notification session ID to update in place
): String {              // data: notifSessionId (String)
    bridge.ctxNotify("hello", sessionId, "Draft output", false, true, null)
}

internal suspend fun ctxNotifySuspend(
    moduleId: String?,
    sessionId: String,
    text: String,
    clearInput: Boolean,
    markDone: Boolean,
    editId: String?,
): String {
    bridge.ctxNotifySuspend("hello", sessionId, "Updated output", false, true, prevId)
}
```

## `ctxClearInput`, `ctxSetText`, `ctxPaste`, `ctxUndo` & `ctxFg`

Composer manipulation helpers (all also have matching `*Suspend` methods routed by `HostBridgeDispatcher.dispatchSuspend()`).

```kotlin
// RPC name: "ctxClearInput" (+ ctxClearInputSuspend)
fun ctxClearInput(moduleId: String?, sessionId: String): String { // data: true
    bridge.ctxClearInput("hello", sessionId)
}

// RPC name: "ctxSetText" (+ ctxSetTextSuspend)
fun ctxSetText(
    moduleId: String?,
    sessionId: String,
    text: String,
    undoText: String?,      // optional prior text saved for undo
): String {                 // data: true
    bridge.ctxSetText("cut", sessionId, "", previousText)
}

// RPC name: "ctxPaste" (+ ctxPasteSuspend)
fun ctxPaste(
    moduleId: String?,
    sessionId: String,
    keepPrefix: String,     // composer prefix kept ahead of pasted content
    undoText: String?,
): String {                 // data: true
    bridge.ctxPaste("paste", sessionId, ctxBefore, null)
}

// RPC name: "ctxUndo" (+ ctxUndoSuspend)
fun ctxUndo(
    moduleId: String?,
    sessionId: String,
    currentText: String,
): String {                 // data: true
    bridge.ctxUndo("undo", sessionId, ctxBefore)
}

// RPC name: "ctxFg" (+ ctxFgSuspend) — pulls FIFO STRONG-matching deferred results
fun ctxFg(
    moduleId: String?,
    sessionId: String,
    precedingText: String,
): String {                 // data: restored message string
    bridge.ctxFg("hello", sessionId, ctxBefore)
}
```
