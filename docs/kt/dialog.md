# Confirmation Dialogs (`HostBridge.showDialog`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/service/PromptStyle.kt`](../../app/src/main/java/com/anonymousx97/rei/service/PromptStyle.kt), [`app/src/main/java/com/anonymousx97/rei/service/assistant/PythonSessionBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/service/assistant/PythonSessionBridge.kt)

Displays a monochrome SwiftSlate confirmation dialog (up to 3 buttons) serialized FIFO under `promptImeMutex` (`showDialogSuspend` fast-path). Routes to `MediaImeService` or fallback `PromptOverlay`.

## `showDialog` / `showDialogSuspend`

Blocks/suspends **off the main thread** until the user taps a button, dismisses, pauses, or hits timeout.

```kotlin
// RPC name: "showDialog"
fun showDialog(
    moduleId: String?, // used for pre-resolved per-module PromptOverlay anchor lookup
    specJson: String,  // title (<=100), subtitle (<=80), details (<=180), body (<=2000),
                       //   header?: {"icon"?: "app"|null (<=32), "text"?: str (<=40), "label"?: str (<=80)} | null,
                       //   footer?: same MetaSlot | null (when neither header nor footer key present, defaults to footer),
                       //   via?: "auto" (IME docked, overlay floating) | "ime" | "overlay",
                       //   buttons?: [ {"id": str, "label": str (<=24), "primary": bool} ] (max 3; default [OK]),
                       //   timeout_ms?: Long (default 60_000, clamped 1_000..120_000),
                       //   cancelable?: Boolean (default true),
                       //   editable?: Boolean (default false; UI renders read-only, returns JSON {"choice","text"} when true)
): String {            // data: buttonId | '{"choice":"...","text":"..."}' | null | err: paused | main_thread
    bridge.showDialog(
        "exec-py",
        """{"title":"py","subtitle":"WhatsApp","body":"print(1)","via":"ime","timeout_ms":60000,"buttons":[{"id":"reject","label":"Reject","primary":false},{"id":"insert","label":"Insert","primary":false},{"id":"allow","label":"Send","primary":true}]}"""
    )
}

internal suspend fun showDialogSuspend(
    moduleId: String?,
    specJson: String,
): String {
    bridge.showDialogSuspend("exec-py", specJson)
}
```
