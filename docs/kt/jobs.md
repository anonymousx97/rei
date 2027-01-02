# Scheduled Jobs & Tasks (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt), [`app/src/main/java/com/anonymousx97/rei/ReiApp.kt`](../../app/src/main/java/com/anonymousx97/rei/ReiApp.kt), [`app/src/main/java/com/anonymousx97/rei/task/TaskSchedule.kt`](../../app/src/main/java/com/anonymousx97/rei/task/TaskSchedule.kt), [`app/src/main/java/com/anonymousx97/rei/task/TaskStore.kt`](../../app/src/main/java/com/anonymousx97/rei/task/TaskStore.kt)

Controls Kotlin's reboot-safe `AlarmManager` scheduler and backup-excluded `tasks.xml` metadata store.

## `jobSchedule`

Persists and schedules a task trigger.

```kotlin
// RPC name: "jobSchedule"
fun jobSchedule(
    moduleId: String?,
    specJson: String,  // required: task_id, kind, value
                       // optional: id (default "job-<8-hex>"), args_json (default "[]"),
                       //   kwargs_json (default "{}"), allow_multiple (default false),
                       //   source ("plugin"|"declared"|"user", default "plugin")
                       // kind values:
                       //   "every":     interval seconds (min 5s)
                       //   "after":     delay seconds (min 1s)
                       //   "at":        future Unix epoch seconds
                       //   "cron":      5-field cron "min hour dom month dow"
                       //   "event":     "boot"|"app_updated"|"screen_on"|"screen_off"|"screen_unlock"|
                       //                "charging_connected"|"charging_disconnected"|"battery_low"|
                       //                "network_available"|"network_lost"|"share_received"|"global_resume"
                       //   "on_launch": Android package name (5s settled debounce)
                       //   "on_leave":  Android package name (5s settled debounce)
): String {            // data: savedJobId (String) | err: paused | invalid_args
    bridge.jobSchedule("rem", """{"task_id":"remind","kind":"cron","value":"30 8 * * *","args_json":"[\"Eggs\"]"}""")
}
```

## `jobRunNow`

Queues `tasks/<taskId>.main(*args, **kwargs)` immediately on `eventExecutor`.

```kotlin
// RPC name: "jobRunNow"
fun jobRunNow(
    moduleId: String?,
    taskId: String,     // non-blank
    argsJson: String,   // JSON array string
    kwargsJson: String, // JSON object string
): String {             // data: true | err: paused | invalid_args
    bridge.jobRunNow("rem", "daily_digest", """["inbox"]""", """{"limit":10}""")
}
```

## `jobList`, `jobCancel` & `jobSetPaused`

Lists public metadata (omits `args_json`/`kwargs_json`), cancels a job, or pauses/resumes it.

```kotlin
// RPC name: "jobList"
fun jobList(): String {  // data: [ {id, task_id, kind, value, enabled, paused, allow_multiple, next_run_at, last_run_at, run_count, last_error, source}, ... ]
    bridge.jobList()
}

// RPC name: "jobCancel"
fun jobCancel(
    jobId: String, // non-blank
): String {        // data: Boolean | err: invalid_args
    bridge.jobCancel("job-1a2b3c4d")
}

// RPC name: "jobSetPaused"
fun jobSetPaused(
    jobId: String, // non-blank
    paused: Boolean,
): String {        // data: Boolean | err: invalid_args
    bridge.jobSetPaused("job-1a2b3c4d", true)
}
```
