# Custom Notifications (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/session/SessionNotificationHelper.kt`](../../app/src/main/java/com/anonymousx97/rei/session/SessionNotificationHelper.kt)

Posts and cancels customizable Android notifications tagged `"custom"`. Tap, dismiss, and button intents route back through `SessionActionReceiver` → `dispatch_notification_callback`.

## `showNotification`

Posts or updates a notification **off the main thread** on `rei_deferred_sessions` (`silent=true`) or `rei_custom_alerts` (`silent=false`).

```kotlin
// RPC name: "showNotification"
fun showNotification(
    moduleId: String?,
    specJson: String,  // id?: Int (>0 to update in place; omitted assigns next ID >= 50_000),
                       //   title: String, body: String,
                       //   sub_text?: String | null, big_text?: String | null,
                       //   ongoing?: Boolean (default false), auto_cancel?: Boolean (default true),
                       //   silent?: Boolean (default true),
                       //   has_tap?: Boolean, has_dismiss?: Boolean,
                       //   progress?: {"current": Int, "max": Int, "indeterminate": Boolean},
                       //   buttons?: [ {"id": String, "label": String} ] (max 3)
): String {            // data: notifId (Int) | err: main_thread | action_failed
    bridge.showNotification(
        "ytdl",
        """{"title":"Download","body":"25%","progress":{"current":25,"max":100,"indeterminate":false},"buttons":[{"id":"cancel","label":"Cancel"}]}"""
    )
}
```

## `cancelNotification`

Cancels a previously posted custom notification by ID.

```kotlin
// RPC name: "cancelNotification"
fun cancelNotification(
    notifId: Int,  // > 0 (else invalid_args)
): String {        // data: true | err: invalid_args
    bridge.cancelNotification(50_001)
}
```
