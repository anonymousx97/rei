package com.anonymousx97.rei.py

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import com.anonymousx97.rei.backgroundThreadFactory
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.py.PyRpcChannel.Companion.toJsonValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Main-process (`p1`) client managing the isolated `:python` [PythonWorkerService] (`p2`) over
 * an abstract Unix [LocalSocket]. Exposes the same surface as [PythonHost] so callers stay simple.
 */
internal class PythonWorkerClient(
    context: Context,
    private val hostBridgeProvider: () -> HostBridge,
    private val isPausedProvider: () -> Boolean
) {
    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val MAX_QUICK_CRASHES = 3
        private const val QUICK_CRASH_WINDOW_MS = 10_000L
        private const val BACKOFF_MS = 5_000L
        private const val WORKER_PING_TIMEOUT_MS = 20_000L
        private const val WATCHDOG_CHECK_INTERVAL_MS = 5_000L
        private const val MAX_WATCHDOG_RESTARTS = 3
        private const val WATCHDOG_RESTART_WINDOW_MS = 60_000L
    }

    private val appContext = context.applicationContext ?: context
    val pythonRoot: File = File(appContext.filesDir, PythonHost.ROOT_DIR_NAME)
    val sdkDir: File = File(pythonRoot, "sdk")
    val builtinsDir: File = File(pythonRoot, "builtins")
    val pluginsDir: File = File(pythonRoot, "plugins")
    val adaptersDir: File = File(pythonRoot, "adapters")
    val tasksDir: File = File(pythonRoot, "tasks")
    val packagesDir: File = File(pythonRoot, "packages")

    private val connectLock = Any()
    private val activeCalls = AtomicInteger(0)

    @Volatile
    private var channel: PyRpcChannel? = null

    @Volatile
    private var serviceConnection: ServiceConnection? = null

    @Volatile
    private var serverSocket: LocalServerSocket? = null

    @Volatile
    private var workerPid: Int = -1

    @Volatile
    private var sdkReady: Boolean = false

    @Volatile
    private var usingFallbackSdk: Boolean = false

    @Volatile
    private var lastCrashAtMs: Long = 0L

    @Volatile
    private var quickCrashCount: Int = 0

    @Volatile
    private var intentionalKill: Boolean = false

    @Volatile
    var onWorkerDisconnected: (() -> Unit)? = null

    @Volatile
    var onWatchdogExhausted: (() -> Unit)? = null

    @Volatile
    private var lastWorkerPingAtMs: Long = 0L

    @Volatile
    private var lastWatchdogScreenOn: Boolean = true

    @Volatile
    private var watchdogRestartCount: Int = 0

    @Volatile
    private var lastWatchdogRestartAtMs: Long = 0L

    @Volatile
    private var watchdogScheduled: Boolean = false

    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val watchdogExecutor = Executors.newSingleThreadExecutor(backgroundThreadFactory("rei-py-watchdog"))
    private val powerManager by lazy { appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager }

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            watchdogScheduled = false
            if (!sdkReady || channel?.isClosed() != false) return
            val paused = isPausedProvider()
            val interactive = try {
                powerManager?.isInteractive != false
            } catch (_: Throwable) {
                true
            }
            val now = SystemClock.elapsedRealtime()
            if (paused || (!interactive && activeCalls.get() == 0)) {
                lastWatchdogScreenOn = interactive
                lastWorkerPingAtMs = now
                scheduleWatchdog()
                return
            }
            if (!lastWatchdogScreenOn && interactive) {
                // Returning from screen-off / Doze: reset grace window so we never false-restart.
                lastWatchdogScreenOn = true
                lastWorkerPingAtMs = now
                scheduleWatchdog()
                return
            }
            lastWatchdogScreenOn = interactive
            val lastPing = lastWorkerPingAtMs
            if (lastPing > 0L && now - lastPing > WORKER_PING_TIMEOUT_MS) {
                handleWatchdogTimeout(now)
                return
            }
            scheduleWatchdog()
        }
    }

    private fun scheduleWatchdog() {
        if (!sdkReady || channel?.isClosed() != false) return
        if (watchdogScheduled) return
        watchdogScheduled = true
        watchdogHandler.postDelayed(watchdogRunnable, WATCHDOG_CHECK_INTERVAL_MS)
    }

    private fun stopWatchdog() {
        watchdogScheduled = false
        watchdogHandler.removeCallbacks(watchdogRunnable)
    }

    private fun handleWatchdogTimeout(now: Long) {
        if (now - lastWatchdogRestartAtMs < WATCHDOG_RESTART_WINDOW_MS) {
            watchdogRestartCount++
        } else {
            watchdogRestartCount = 1
        }
        lastWatchdogRestartAtMs = now
        val attempt = watchdogRestartCount
        if (attempt > MAX_WATCHDOG_RESTARTS) {
            LogBuffer.log("Python", "watchdog exhausted after $MAX_WATCHDOG_RESTARTS restarts — pausing")
            watchdogRestartCount = 0
            try {
                watchdogExecutor.execute {
                    killWorker()
                    onWatchdogExhausted?.invoke()
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
            }
            return
        }
        LogBuffer.log("Python", "watchdog timeout (no ping > ${WORKER_PING_TIMEOUT_MS}ms); restarting ($attempt/$MAX_WATCHDOG_RESTARTS)")
        try {
            watchdogExecutor.execute {
                val ok = hardRestart()
                if (!ok && attempt >= MAX_WATCHDOG_RESTARTS) {
                    killWorker()
                    onWatchdogExhausted?.invoke()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    fun isStarted(): Boolean = channel?.isClosed() == false && sdkReady

    fun isUsingFallbackSdk(): Boolean = usingFallbackSdk

    fun listInstalledPackages(): List<InstalledPackage> = PythonPackages.listInstalled(packagesDir)

    fun deletePackages(targets: List<InstalledPackage>): Int = PythonPackages.delete(packagesDir, targets)

    fun ensureDirs() {
        if (!pythonRoot.exists()) pythonRoot.mkdirs()
        for (name in PythonHost.STRUCTURAL_DIRS) {
            val dir = File(pythonRoot, name)
            if (!dir.exists()) dir.mkdirs()
        }
    }

    fun bootstrapSdk(divergedSdkFiles: List<String> = emptyList()): Boolean {
        val ch = ensureConnected() ?: return false
        if (sdkReady) return true
        val args = JSONArray()
            .put(JSONArray(divergedSdkFiles))
            .put(isPausedProvider())
        val res = ch.call("bootstrap_sdk", args, timeoutMs = 30_000L)
        val payload = res.optJSONObject("d") ?: (if (res.optString("d").startsWith("{")) {
            try { JSONObject(res.optString("d")) } catch (_: Throwable) { null }
        } else null)
        val ok = res.optBoolean("ok", false) && payload?.optBoolean("ok", false) == true
        if (ok) {
            usingFallbackSdk = payload?.optBoolean("fallback", false) ?: false
            sdkReady = true
            lastWorkerPingAtMs = SystemClock.elapsedRealtime()
            scheduleWatchdog()
        }
        return ok
    }

    fun reloadSdk(divergedSdkFiles: List<String> = emptyList()): Boolean {
        val ch = ensureConnected() ?: return false
        val args = JSONArray()
            .put(JSONArray(divergedSdkFiles))
            .put(isPausedProvider())
        val res = ch.call("reload_sdk", args, timeoutMs = 30_000L)
        val payload = res.optJSONObject("d") ?: (if (res.optString("d").startsWith("{")) {
            try { JSONObject(res.optString("d")) } catch (_: Throwable) { null }
        } else null)
        val ok = res.optBoolean("ok", false) && payload?.optBoolean("ok", false) == true
        if (ok) {
            usingFallbackSdk = payload?.optBoolean("fallback", false) ?: false
            sdkReady = true
            lastWorkerPingAtMs = SystemClock.elapsedRealtime()
            scheduleWatchdog()
        }
        return ok
    }

    fun hardRestart(divergedSdkFiles: List<String> = emptyList()): Boolean {
        LogBuffer.log("Python", "hard restart: respawning :python worker")
        killWorker()
        return bootstrapSdk(divergedSdkFiles)
    }

    fun onPaused() {
        stopWatchdog()
        val ch = channel
        ch?.failAllPending(HostBridge.CODE_PAUSED)
        if (activeCalls.get() > 0) {
            LogBuffer.log("Python", "pause: killing active :python worker (calls=${activeCalls.get()})")
            killWorker()
        } else if (ch != null && !ch.isClosed()) {
            ch.callNoWait("set_paused", JSONArray().put(true))
        }
    }

    fun onResumed() {
        val ch = channel
        if (ch != null && !ch.isClosed()) {
            lastWorkerPingAtMs = SystemClock.elapsedRealtime()
            scheduleWatchdog()
            ch.callNoWait("set_paused", JSONArray().put(false))
        }
    }

    fun setPaused(paused: Boolean) {
        if (paused) onPaused() else onResumed()
    }

    fun reloadAll(globalPrefix: String): String? = callWorkerStr("reload_all", JSONArray().put(globalPrefix))

    fun reloadScope(scope: String, globalPrefix: String): String? =
        callWorkerStr("reload_scope", JSONArray().put(scope).put(globalPrefix))

    fun readMeta(filePath: String): String? = callWorkerStr("read_meta", JSONArray().put(filePath))

    fun dispatchCommand(cmdId: String, ctxJson: String): String? =
        callWorkerStr("dispatch_command", JSONArray().put(cmdId).put(ctxJson), trackActive = true)

    suspend fun dispatchCommandSuspend(cmdId: String, ctxJson: String): String? =
        callWorkerStrSuspend("dispatch_command", JSONArray().put(cmdId).put(ctxJson), trackActive = true)

    fun dispatchEvent(packageName: String, eventName: String, payloadJson: String): String? =
        callWorkerStr(
            "dispatch_event",
            JSONArray().put(packageName).put(eventName).put(payloadJson),
            trackActive = true
        )

    suspend fun dispatchEventSuspend(packageName: String, eventName: String, payloadJson: String): String? =
        callWorkerStrSuspend(
            "dispatch_event",
            JSONArray().put(packageName).put(eventName).put(payloadJson),
            trackActive = true
        )

    fun dispatchNotificationCallback(notifId: Int, eventKind: String, actionId: String = ""): String? =
        callWorkerStr(
            "dispatch_notification_callback",
            JSONArray().put(notifId).put(eventKind).put(actionId),
            trackActive = true
        )

    fun dispatchOverlayCallback(
        overlayId: String,
        eventKind: String,
        nodeId: String = "",
        selectedIdsJson: String = "[]"
    ): String? =
        callWorkerStr(
            "dispatch_overlay_callback",
            JSONArray().put(overlayId).put(eventKind).put(nodeId).put(selectedIdsJson),
            trackActive = true
        )

    fun runTask(jobId: String, taskId: String, argsJson: String = "[]", kwargsJson: String = "{}"): String? =
        callWorkerStr(
            "run_task",
            JSONArray().put(jobId).put(taskId).put(argsJson).put(kwargsJson),
            trackActive = true
        )

    fun callAdapter(packageName: String, func: String, vararg args: Any?): String? {
        val extra = JSONArray()
        for (a in args) extra.put(toJsonValue(a))
        return callWorkerStr("call_adapter", JSONArray().put(packageName).put(func).put(extra), trackActive = true)
    }

    suspend fun callAdapterSuspend(packageName: String, func: String, vararg args: Any?): String? {
        val extra = JSONArray()
        for (a in args) extra.put(toJsonValue(a))
        return callWorkerStrSuspend("call_adapter", JSONArray().put(packageName).put(func).put(extra), trackActive = true)
    }

    fun callSdk(moduleName: String, funcName: String, vararg args: Any?): String? {
        val extra = JSONArray()
        for (a in args) extra.put(toJsonValue(a))
        return callWorkerStr("call_sdk", JSONArray().put(moduleName).put(funcName).put(extra))
    }

    suspend fun callSdkSuspend(moduleName: String, funcName: String, vararg args: Any?): String? {
        val extra = JSONArray()
        for (a in args) extra.put(toJsonValue(a))
        return callWorkerStrSuspend("call_sdk", JSONArray().put(moduleName).put(funcName).put(extra))
    }

    fun evalRepl(code: String): Pair<Boolean, String> {
        val ch = ensureConnected() ?: return false to "Python worker unavailable"
        if (!sdkReady && !bootstrapSdk()) return false to "Python SDK initialization failed"
        activeCalls.incrementAndGet()
        return try {
            val res = ch.call("eval_repl", JSONArray().put(code))
            val payload = res.optJSONObject("d")
            if (res.optBoolean("ok", false) && payload != null) {
                payload.optBoolean("ok", false) to payload.optString("text", "None")
            } else {
                false to res.optString("e", "worker_died")
            }
        } finally {
            activeCalls.decrementAndGet()
        }
    }

    fun previewReqs(reqs: List<String>): String? =
        callWorkerStr("preview_reqs", JSONArray().put(JSONArray(reqs)))

    fun installReqs(reqs: List<String>): String? =
        callWorkerStr("install_reqs", JSONArray().put(JSONArray(reqs)), trackActive = true)

    fun collectGarbage() {
        val ch = channel
        if (ch != null && !ch.isClosed()) {
            ch.callNoWait("collect_garbage")
        }
    }

    private fun callWorkerStr(method: String, args: JSONArray, trackActive: Boolean = false): String? {
        val ch = ensureConnected() ?: return null
        if (!sdkReady && method != "bootstrap_sdk" && method != "reload_sdk") {
            return HostBridge.errJson("worker_respawned", "worker_not_bootstrapped")
        }
        if (trackActive) activeCalls.incrementAndGet()
        return try {
            decodeWorkerStrResponse(ch.call(method, args))
        } finally {
            if (trackActive) activeCalls.decrementAndGet()
        }
    }

    private suspend fun callWorkerStrSuspend(
        method: String,
        args: JSONArray,
        trackActive: Boolean = false
    ): String? {
        val ch = channel?.takeIf { !it.isClosed() }
            ?: withContext(Dispatchers.IO) { ensureConnected() }
            ?: return null
        if (!sdkReady && method != "bootstrap_sdk" && method != "reload_sdk") {
            return HostBridge.errJson("worker_respawned", "worker_not_bootstrapped")
        }
        if (trackActive) activeCalls.incrementAndGet()
        return try {
            decodeWorkerStrResponse(ch.callSuspend(method, args))
        } finally {
            if (trackActive) activeCalls.decrementAndGet()
        }
    }

    private fun decodeWorkerStrResponse(res: JSONObject): String? {
        if (!res.optBoolean("ok", false)) {
            val err = res.optString("e", "")
            if (err == HostBridge.CODE_PAUSED) return HostBridge.errJson(HostBridge.CODE_PAUSED, "paused")
            if (err == "worker_died") return HostBridge.errJson("worker_died", "worker_died")
            return null
        }
        return if (res.isNull("d")) null else res.optString("d", "")
    }

    private fun ensureConnected(): PyRpcChannel? {
        channel?.takeIf { !it.isClosed() }?.let { return it }
        return synchronized(connectLock) {
            channel?.takeIf { !it.isClosed() }?.let { return@synchronized it }
            val now = SystemClock.elapsedRealtime()
            if (quickCrashCount >= MAX_QUICK_CRASHES && now - lastCrashAtMs < BACKOFF_MS) {
                LogBuffer.log("Python", "worker respawn backed off")
                return@synchronized null
            }
            ensureDirs()
            val socketName = "rei_py_${UUID.randomUUID()}"
            val server = try {
                LocalServerSocket(socketName)
            } catch (e: Throwable) {
                LogBuffer.logError("Python", "LocalServerSocket failed", e)
                return@synchronized null
            }
            val accepted = CountDownLatch(1)
            val holder = arrayOfNulls<LocalSocket>(1)
            backgroundThreadFactory("ReiPyAccept").newThread {
                try {
                    val client = server.accept()
                    if (client.peerCredentials?.uid == Process.myUid()) {
                        holder[0] = client
                    } else {
                        client.close()
                    }
                } catch (_: Throwable) {
                } finally {
                    accepted.countDown()
                }
            }.start()

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
                override fun onServiceDisconnected(name: ComponentName?) {
                    handleWorkerDisconnect()
                }
            }
            val intent = Intent(appContext, PythonWorkerService::class.java).apply {
                putExtra(PythonWorkerService.EXTRA_SOCKET_NAME, socketName)
            }
            val bound = try {
                appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            } catch (e: Throwable) {
                LogBuffer.logError("Python", "bind PythonWorkerService failed", e)
                false
            }
            if (!bound || !accepted.await(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS) || holder[0] == null) {
                try { server.close() } catch (_: Throwable) {}
                try { appContext.unbindService(conn) } catch (_: Throwable) {}
                LogBuffer.log("Python", "worker connect timed out")
                return@synchronized null
            }
            try { server.close() } catch (_: Throwable) {}
            val clientSocket = holder[0]!!
            val dispatcher = HostBridgeDispatcher(hostBridgeProvider())
            intentionalKill = false
            lateinit var rpc: PyRpcChannel
            rpc = PyRpcChannel(
                socket = clientSocket,
                threadPrefix = "ReiPyC",
                onRequestSuspend = { method, args ->
                    when (method) {
                        "hello", "log", "worker_ping" -> handleControlRequest(method, args)
                        "host" -> {
                            val hostMethod = PyRpcChannel.optString(args, 0, "")
                            val hostArgs = args.optJSONArray(1) ?: JSONArray()
                            dispatcher.dispatchSuspend(hostMethod, hostArgs)
                        }
                        else -> null
                    }
                },
                onClosed = {
                    if (channel === rpc) handleWorkerDisconnect()
                }
            )
            serverSocket = server
            serviceConnection = conn
            channel = rpc
            sdkReady = false
            usingFallbackSdk = false
            rpc.start()
            LogBuffer.log("Python", ":python worker connected")
            rpc
        }
    }

    private fun handleControlRequest(method: String, args: JSONArray): Any? = when (method) {
        "hello" -> {
            workerPid = PyRpcChannel.optInt(args, 0, -1)
            lastWorkerPingAtMs = SystemClock.elapsedRealtime()
            true
        }
        "worker_ping" -> {
            lastWorkerPingAtMs = SystemClock.elapsedRealtime()
            true
        }
        "log" -> {
            val tag = PyRpcChannel.optString(args, 0, "Python")
            val msg = PyRpcChannel.optString(args, 1, "")
            if (PyRpcChannel.optBool(args, 2, false)) {
                LogBuffer.logVerbose(tag, msg)
            } else {
                LogBuffer.log(tag, msg)
            }
            true
        }
        else -> null
    }

    private fun handleWorkerDisconnect() {
        stopWatchdog()
        val wasIntentional = intentionalKill
        val oldConn = serviceConnection
        serviceConnection = null
        serverSocket = null
        channel = null
        workerPid = -1
        sdkReady = false
        if (oldConn != null) {
            try { appContext.unbindService(oldConn) } catch (_: Throwable) {}
        }
        onWorkerDisconnected?.invoke()
        if (!wasIntentional) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastCrashAtMs < QUICK_CRASH_WINDOW_MS) {
                quickCrashCount++
            } else {
                quickCrashCount = 1
            }
            lastCrashAtMs = now
            LogBuffer.log("Python", ":python worker exited unexpectedly (crashes=$quickCrashCount)")
        }
    }

    fun killWorker() {
        stopWatchdog()
        intentionalKill = true
        val pid: Int
        val oldCh: PyRpcChannel?
        val oldConn: ServiceConnection?
        synchronized(connectLock) {
            pid = workerPid
            oldCh = channel
            oldConn = serviceConnection
            workerPid = -1
            channel = null
            serviceConnection = null
            serverSocket = null
            sdkReady = false
            usingFallbackSdk = false
        }
        oldCh?.close()
        if (oldConn != null) {
            try { appContext.unbindService(oldConn) } catch (_: Throwable) {}
        }
        onWorkerDisconnected?.invoke()
        if (pid > 0 && pid != Process.myPid()) {
            try {
                Process.killProcess(pid)
            } catch (_: Throwable) {
            }
        }
    }
}
