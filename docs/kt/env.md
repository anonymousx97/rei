# Read-Only Module Env (`HostBridge`)

Source: [`app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt`](../../app/src/main/java/com/anonymousx97/rei/py/HostBridge.kt)

Scoped read-only access to Keystore AES-256-GCM encrypted per-module / per-task environment variables stored in backup-excluded `module_env.xml`.

## `envGet`

Reads one secret scoped to `moduleId`. Both `moduleId` and `key` are validated against `ModuleLimits`.

```kotlin
// RPC name: "envGet"
fun envGet(
    moduleId: String?, // must pass ModuleLimits.isValidModuleId()
    key: String,       // must pass ModuleLimits.isValidEnvKey()
): String {            // data: value (String | null) | err: paused | invalid_args ("invalid_env_key")
    bridge.envGet("my_plugin", "API_KEY")
}
```

## `envKeys`

Lists configured key names for `moduleId` (never returns secret values).

```kotlin
// RPC name: "envKeys"
fun envKeys(
    moduleId: String?, // must pass ModuleLimits.isValidModuleId()
): String {            // data: [ "API_KEY", ... ] | err: paused | invalid_args ("invalid_module_id")
    bridge.envKeys("my_plugin")
}
```
