# `PythonHost` & Worker RPC Protocol

Source: [`app/src/main/java/com/anonymousx97/rei/py/PythonHost.kt`](../../app/src/main/java/com/anonymousx97/rei/py/PythonHost.kt), [`app/src/main/java/com/anonymousx97/rei/py/PythonWorkerClient.kt`](../../app/src/main/java/com/anonymousx97/rei/py/PythonWorkerClient.kt), [`app/src/main/java/com/anonymousx97/rei/py/PyRpcChannel.kt`](../../app/src/main/java/com/anonymousx97/rei/py/PyRpcChannel.kt), [`app/src/main/python/rei_rpc.py`](../../app/src/main/python/rei_rpc.py)

Documents the `PythonHost` members read directly by `rei_rpc.py` inside `:python` plus the full-duplex JSON-line protocol between `p1` (`PythonWorkerClient`) and `p2` (`PythonWorkerService` / `rei_rpc.py`).

## `PythonHost` (Accessed Directly by `rei_rpc.py`)

Both `HostBridge` and `PythonHost` must stay `-keep` in `app/proguard-rules.pro`.

```kotlin
internal class PythonHost(context: Context) {
    val packagesDir: File  // read via host.packagesDir.getPath() during install_reqs

    // Attach Python's emit_log(tag, msg, verbose) callback as the worker log sink
    fun setLogSinkForRpc(
        pyCallback: PyObject?,  // callable(tag: str, msg: str, verbose: bool) | null
    ) {
        host.setLogSinkForRpc(client.emit_log)
    }

    // Bootstrap sdk (preferring filesDir/python/sdk/, falling back to APK-bundled copy)
    fun bootstrapSdkForRpc(
        bridge: PyObject,           // rei_rpc.RpcBridge proxy
        divergedSdkFiles: PyObject?,// Python list[str] of diverged SDK filenames
    ): Boolean {
        val ok = host.bootstrapSdkForRpc(bridge, diverged)
    }

    // Clear sys.modules["sdk*"] and re-bootstrap sdk
    fun reloadSdkForRpc(
        bridge: PyObject,
        divergedSdkFiles: PyObject?,
    ): Boolean {
        val ok = host.reloadSdkForRpc(bridge, diverged)
    }

    // True when custom filesDir/python/sdk/ failed and bundled fallback is active
    fun isUsingFallbackSdk(): Boolean {
        val fallback = host.isUsingFallbackSdk()
    }

    // Evaluate Python code in REPL namespace (serialized on replLock)
    fun evalReplJson(
        code: String,
    ): String {  // JSON {"ok": Boolean, "text": String}
        val resJson = host.evalReplJson("1 + 2")
    }
}
```

## JSON-Line Wire Frame Format (`PyRpcChannel` ↔ `rei_rpc.py`)

Newline-delimited UTF-8 JSON over abstract Unix socket `\x00<socket_name>` (`SO_PEERCRED` UID verified, `16 MiB` max line, `120s` default timeout).

```kotlin
// Request frame (id = 0 for fire-and-forget callNoWait)
// {"t": "req", "id": 1, "m": "<method>", "a": [arg0, arg1, ...]}

// Response frame
// {"t": "res", "id": 1, "ok": true,  "d": <value|null>}
// {"t": "res", "id": 1, "ok": false, "e": "<error_code_or_msg>"}

// Python (:python) -> Kotlin (p1) methods handled by PythonWorkerClient:
//   "hello"       [workerPid: Int]                           -> true
//   "worker_ping" []                                         -> true (every 10s; 20s timeout watchdog)
//   "log"         [tag: String, msg: String, verbose: Bool]  -> true
//   "host"        [hostMethod: String, hostArgs: JSONArray]  -> HostBridgeDispatcher.dispatchSuspend()

// Kotlin (p1) -> Python (:python) methods handled by rei_rpc._RpcClient._dispatch():
//   "bootstrap_sdk"                  [divergedSdkFiles: list[str], initialPaused: bool] -> {ok, fallback}
//   "reload_sdk"                     [divergedSdkFiles: list[str], initialPaused: bool] -> {ok, fallback}
//   "reload_all"                     [globalPrefix: str]                                -> JSON string
//   "reload_scope"                   [scope: str, globalPrefix: str]                    -> JSON string
//   "read_meta"                      [filePath: str]                                    -> JSON string
//   "dispatch_command"               [cmdId: str, ctxJson: str]                         -> JSON string
//   "dispatch_event"                 [packageName: str, eventName: str, payloadJson: str] -> JSON string
//   "dispatch_notification_callback" [notifId: int, eventKind: str, actionId: str]      -> JSON string
//   "dispatch_overlay_callback"      [overlayId: str, eventKind: str, nodeId: str, selectedIdsJson: str] -> JSON string
//   "run_task"                       [jobId: str, taskId: str, argsJson: str, kwargsJson: str] -> JSON string
//   "call_adapter"                   [packageName: str, func: str, extraArgs: list]     -> str | null
//   "call_sdk"                       [moduleName: str, funcName: str, extraArgs: list]  -> str | null
//   "eval_repl"                      [code: str]                                        -> JSON string
//   "preview_reqs"                   [reqs: list[str]]                                  -> JSON string
//   "install_reqs"                   [reqs: list[str]]                                  -> JSON string
//   "set_paused"                     [paused: bool]                                     -> true (fire-and-forget)
//   "collect_garbage"                []                                                 -> true (fire-and-forget)
```
