package com.anonymousx97.rei

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import com.anonymousx97.rei.backup.BackupIo
import com.anonymousx97.rei.dev.DevModeConfig
import com.anonymousx97.rei.dev.DevModeHandler
import com.anonymousx97.rei.dev.DevModeServer
import com.anonymousx97.rei.device.DeviceController
import com.anonymousx97.rei.manager.CommandManager
import com.anonymousx97.rei.manager.DumpBuffer
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.manager.RamPolicy
import com.anonymousx97.rei.manager.SecurityGuard
import com.anonymousx97.rei.mem.BotEventBus
import com.anonymousx97.rei.mem.MemStore
import com.anonymousx97.rei.module.ModuleInstallResult
import com.anonymousx97.rei.module.ModuleEnvStore
import com.anonymousx97.rei.module.ModuleRuntime
import com.anonymousx97.rei.py.HostBridge
import com.anonymousx97.rei.py.PythonWorkerClient
import com.anonymousx97.rei.py.SessionBridgeActions
import com.anonymousx97.rei.service.CardRenderer
import com.anonymousx97.rei.service.GestureSpec
import com.anonymousx97.rei.service.MediaNotificationListener
import com.anonymousx97.rei.service.ServiceBridgeHolder
import com.anonymousx97.rei.session.SessionManager
import com.anonymousx97.rei.session.SessionNotificationHelper
import com.anonymousx97.rei.session.SessionRecord
import com.anonymousx97.rei.storage.ConfinedStorage
import com.anonymousx97.rei.task.ScheduledJob
import com.anonymousx97.rei.task.TaskScheduler
import com.anonymousx97.rei.task.TaskStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal fun backgroundThreadFactory(name: String): ThreadFactory = ThreadFactory { r ->
    Thread({
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        } catch (_: Throwable) {
        }
        r.run()
    }, name).apply { isDaemon = true }
}

class ReiApp : Application() {
    companion object {
        const val TAG = "ReiCrash"
        /** Pref key (settings store) holding the timestamp of the last uncaught process crash. */
        const val PREF_SERVICE_DIED_AT = "service_died_at"
        const val PREF_DUMP_HELPER_NOTIF = "dump_helper_notif"
    }

    internal lateinit var securityGuard: SecurityGuard
        private set
    internal lateinit var ramPolicy: RamPolicy
        private set
    internal lateinit var memStore: MemStore
        private set
    internal lateinit var confinedStorage: ConfinedStorage
        private set
    internal lateinit var pythonHost: PythonWorkerClient
        private set
    internal lateinit var hostBridge: HostBridge
        private set
    internal lateinit var moduleRuntime: ModuleRuntime
        private set
    internal lateinit var moduleEnvStore: ModuleEnvStore
        private set
    internal lateinit var sessionManager: SessionManager
        private set
    internal lateinit var serviceBridge: ServiceBridgeHolder
        private set
    internal lateinit var devModeConfig: DevModeConfig
        private set
    internal lateinit var taskStore: TaskStore
        private set
    internal lateinit var taskScheduler: TaskScheduler
        private set
    internal lateinit var deviceController: DeviceController
        private set

    @Volatile
    private var activeSessionActions: SessionBridgeActions? = null
    @Volatile
    internal var isRuntimeReady: Boolean = false
    private val devLock = Any()
    private var devModeServer: DevModeServer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    internal val backendExecutor = Executors.newSingleThreadExecutor(backgroundThreadFactory("ReiBackend"))
    internal val backendDispatcher: ExecutorCoroutineDispatcher = backendExecutor.asCoroutineDispatcher()
    private val eventExecutor = Executors.newSingleThreadExecutor(backgroundThreadFactory("ReiEvents"))
    internal val receiverExecutor = ThreadPoolExecutor(
        1,
        2,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(32),
        backgroundThreadFactory("ReiReceiver")
    ).apply { allowCoreThreadTimeOut(true) }

    /**
     * Guards `BroadcastReceiver.goAsync()` with an idempotent timeout under Android's ~10 s ANR
     * limit and executes [block] on the shared bounded executor.
     */
    internal fun createGuardedFinish(
        pending: BroadcastReceiver.PendingResult,
        timeoutMs: Long = 8_000L
    ): () -> Unit {
        val finished = AtomicBoolean(false)
        lateinit var timeoutRunnable: Runnable
        val finish = {
            if (finished.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(timeoutRunnable)
                try {
                    pending.finish()
                } catch (_: Exception) {
                }
            }
        }
        timeoutRunnable = Runnable { finish() }
        mainHandler.postDelayed(timeoutRunnable, timeoutMs)
        return finish
    }

    internal fun submitReceiverWork(
        pending: BroadcastReceiver.PendingResult,
        executor: java.util.concurrent.Executor = receiverExecutor,
        timeoutMs: Long = 8_000L,
        block: () -> Unit
    ): Boolean {
        val finishOnce = createGuardedFinish(pending, timeoutMs)
        return try {
            executor.execute {
                try {
                    block()
                } catch (e: Exception) {
                    LogBuffer.log("Receiver", "bg error (${e.javaClass.simpleName})")
                } finally {
                    finishOnce()
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            finishOnce()
            false
        }
    }

    internal fun shareMemUri(
        moduleId: String?,
        memId: String,
        targetPackage: String?
    ): Pair<String?, String?> {
        if (securityGuard.isPaused()) return null to HostBridge.CODE_PAUSED
        if (memStore.get(memId) == null) return null to HostBridge.CODE_MEM_NOT_FOUND
        val uri = MemStore.contentUriFor(this, memId)
        if (!targetPackage.isNullOrBlank()) {
            val allowed = if (moduleId != null) {
                moduleRuntime.isModulePackageAllowed(moduleId, targetPackage)
            } else {
                securityGuard.isAllowed(targetPackage)
            }
            if (!allowed) return null to HostBridge.CODE_APP_NOT_ALLOWED
            try {
                grantUriPermission(targetPackage, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
                return null to "grant_failed"
            }
        }
        return uri.toString() to null
    }

    internal fun shareMemIntent(
        moduleId: String?,
        memId: String,
        targetPackage: String?,
        caption: String?
    ): String {
        if (securityGuard.isPaused()) return HostBridge.errJson(HostBridge.CODE_PAUSED, "paused")
        val entry = memStore.get(memId) ?: return HostBridge.errJson(HostBridge.CODE_MEM_NOT_FOUND, "mem entry missing or expired")
        val uri = MemStore.contentUriFor(this, memId)
        val safePkg = targetPackage?.takeIf { it.isNotBlank() }
        if (safePkg != null) {
            val allowed = if (moduleId != null) {
                moduleRuntime.isModulePackageAllowed(moduleId, safePkg)
            } else {
                securityGuard.isAllowed(safePkg)
            }
            if (!allowed) return HostBridge.errJson(HostBridge.CODE_APP_NOT_ALLOWED, "app not allowed")
            try {
                grantUriPermission(safePkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
                return HostBridge.errJson(HostBridge.CODE_ACTION_FAILED, "grant_failed")
            }
        }
        return try {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = entry.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                if (!caption.isNullOrEmpty()) putExtra(Intent.EXTRA_TEXT, caption)
                clipData = android.content.ClipData.newRawUri(entry.displayName, uri)
                if (safePkg != null) setPackage(safePkg)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launch = if (safePkg != null) sendIntent else {
                Intent.createChooser(sendIntent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(launch)
            HostBridge.okJson(true)
        } catch (_: Exception) {
            HostBridge.errJson(HostBridge.CODE_ACTION_FAILED, "share_failed")
        }
    }

    internal fun readNowPlaying(moduleId: String?, includeArt: Boolean): String {
        if (securityGuard.isPaused()) return HostBridge.errJson(HostBridge.CODE_PAUSED, "paused")
        val (json, err) = MediaNotificationListener.readNowPlaying(this, moduleId, includeArt)
        return when {
            err == "notification_access_required" ->
                HostBridge.errJson(HostBridge.CODE_PERMISSION_DENIED, err)
            err != null -> HostBridge.errJson(HostBridge.CODE_ACTION_FAILED, err)
            else -> HostBridge.okJson(json)
        }
    }

    internal fun renderCardToMem(moduleId: String?, specJson: String): String {
        if (securityGuard.isPaused()) return HostBridge.errJson(HostBridge.CODE_PAUSED, "paused")
        val (json, err) = CardRenderer.renderToMem(this, moduleId, specJson)
        return if (json != null) {
            HostBridge.okJson(json)
        } else {
            val code = when (err) {
                "invalid_args" -> HostBridge.CODE_INVALID_ARGS
                "quota_exceeded" -> HostBridge.CODE_QUOTA_EXCEEDED
                else -> HostBridge.CODE_ACTION_FAILED
            }
            HostBridge.errJson(code, err ?: "render_failed")
        }
    }

    private val appFallbackActions = object : SessionBridgeActions {
        override fun memShareUri(
            moduleId: String?,
            memId: String,
            targetPackage: String?
        ): Pair<String?, String?> = shareMemUri(moduleId, memId, targetPackage)

        override fun memShareIntent(
            moduleId: String?,
            memId: String,
            targetPackage: String?,
            caption: String?
        ): String = shareMemIntent(moduleId, memId, targetPackage, caption)

        override fun memRenderCard(moduleId: String?, specJson: String): String =
            renderCardToMem(moduleId, specJson)

        override fun nowPlaying(moduleId: String?, includeArt: Boolean): String =
            readNowPlaying(moduleId, includeArt)

        override fun maxGlobalRamBytes(): Long = ramPolicy.getMaxRamBytes()

        override fun externalGlobalRamBytes(): Long = currentNonMemRamBytes()

        override fun externalModuleRamBytes(moduleId: String): Long =
            sessionManager.modulePayloadBytes(moduleId)

        override fun showNotification(moduleId: String?, specJson: String): String =
            showCustomNotification(specJson)

        override fun cancelNotification(notifId: Int): String =
            cancelCustomNotification(notifId)

        override fun jobSchedule(moduleId: String?, specJson: String): String =
            scheduleJobFromJson(specJson)

        override fun jobRunNow(moduleId: String?, taskId: String, argsJson: String, kwargsJson: String): String =
            runTaskNow(taskId, argsJson, kwargsJson)

        override fun jobList(): String = listJobsJson()

        override fun jobCancel(jobId: String): String = HostBridge.okJson(taskScheduler.cancel(jobId))

        override fun jobSetPaused(jobId: String, paused: Boolean): String =
            HostBridge.okJson(taskScheduler.setPaused(jobId, paused))

        override fun deviceControl(moduleId: String?, action: String, argJson: String?): String =
            executeDeviceControl(action, argJson)
    }

    internal fun executeDeviceControl(action: String, argJson: String?): String {
        if (securityGuard.isPaused()) return HostBridge.errJson(HostBridge.CODE_PAUSED, "paused")
        fun mapErr(err: String?): String = when (err) {
            DeviceController.ERR_WRITE_SETTINGS, DeviceController.ERR_DND_ACCESS -> HostBridge.CODE_PERMISSION_DENIED
            DeviceController.ERR_INVALID_ARGS -> HostBridge.CODE_INVALID_ARGS
            else -> HostBridge.CODE_ACTION_FAILED
        }
        return when (action) {
            "get_volume" -> {
                val (d, e) = deviceController.getVolume(argJson.orEmpty().ifBlank { "music" })
                if (d != null) HostBridge.okJson(d) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "set_volume" -> try {
                val obj = JSONObject(argJson.orEmpty())
                val (ok, e) = deviceController.setVolume(obj.optString("stream", "music"), obj.optInt("level", 0))
                if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapErr(e), e ?: "failed")
            } catch (_: Exception) {
                HostBridge.errJson(HostBridge.CODE_INVALID_ARGS, "invalid_args")
            }
            "get_ringer_mode" -> {
                val (m, e) = deviceController.getRingerMode()
                if (m != null) HostBridge.okJson(m) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "set_ringer_mode" -> {
                val (ok, e) = deviceController.setRingerMode(argJson.orEmpty())
                if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "get_dnd" -> {
                val (m, e) = deviceController.getDnd()
                if (m != null) HostBridge.okJson(m) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "set_dnd" -> {
                val (ok, e) = deviceController.setDnd(argJson.orEmpty())
                if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "get_brightness" -> {
                val (v, e) = deviceController.getBrightness()
                if (v != null) HostBridge.okJson(v) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "set_brightness" -> {
                val v = argJson?.toIntOrNull() ?: return HostBridge.errJson(HostBridge.CODE_INVALID_ARGS, "invalid_args")
                val (ok, e) = deviceController.setBrightness(v)
                if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "get_auto_brightness" -> {
                val (v, e) = deviceController.getAutoBrightness()
                if (v != null) HostBridge.okJson(v) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "set_auto_brightness" -> {
                val (ok, e) = deviceController.setAutoBrightness(argJson == "true")
                if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "get_screen_timeout" -> {
                val (v, e) = deviceController.getScreenTimeout()
                if (v != null) HostBridge.okJson(v) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "set_screen_timeout" -> {
                val v = argJson?.toIntOrNull() ?: return HostBridge.errJson(HostBridge.CODE_INVALID_ARGS, "invalid_args")
                val (ok, e) = deviceController.setScreenTimeout(v)
                if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "get_auto_rotate" -> {
                val (v, e) = deviceController.getAutoRotate()
                if (v != null) HostBridge.okJson(v) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "set_auto_rotate" -> {
                val (ok, e) = deviceController.setAutoRotate(argJson == "true")
                if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "set_flashlight" -> {
                val (ok, e) = deviceController.setFlashlight(argJson == "true")
                if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "get_battery" -> {
                val (d, e) = deviceController.getBattery()
                if (d != null) HostBridge.okJson(d) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            "get_network" -> {
                val (d, e) = deviceController.getNetwork()
                if (d != null) HostBridge.okJson(d) else HostBridge.errJson(mapErr(e), e ?: "failed")
            }
            else -> HostBridge.errJson(HostBridge.CODE_INVALID_ARGS, "unknown_device_action")
        }
    }

    internal fun scheduleJobFromJson(specJson: String): String = try {
        val obj = JSONObject(specJson)
        val taskId = obj.optString("task_id", "").trim()
        val kind = obj.optString("kind", "").trim()
        val value = obj.optString("value", "").trim()
        if (taskId.isEmpty() || kind.isEmpty() || value.isEmpty()) {
            HostBridge.errJson(HostBridge.CODE_INVALID_ARGS, "invalid_job_spec")
        } else {
            val id = obj.optString("id", "").trim().ifEmpty { "job-${UUID.randomUUID().toString().take(8)}" }
            val job = ScheduledJob(
                id = id,
                taskId = taskId,
                kind = kind,
                value = value,
                argsJson = obj.optString("args_json", "[]").ifBlank { "[]" },
                kwargsJson = obj.optString("kwargs_json", "{}").ifBlank { "{}" },
                allowMultiple = obj.optBoolean("allow_multiple", false),
                source = obj.optString("source", ScheduledJob.SOURCE_PLUGIN).ifBlank { ScheduledJob.SOURCE_PLUGIN }
            )
            val saved = taskScheduler.schedule(job)
            if (saved != null) HostBridge.okJson(saved.id)
            else HostBridge.errJson(HostBridge.CODE_INVALID_ARGS, "invalid_schedule")
        }
    } catch (_: Exception) {
        HostBridge.errJson(HostBridge.CODE_INVALID_ARGS, "invalid_job_spec")
    }

    internal fun runTaskNow(taskId: String, argsJson: String, kwargsJson: String): String {
        if (taskId.isBlank()) return HostBridge.errJson(HostBridge.CODE_INVALID_ARGS, "invalid_task_id")
        if (securityGuard.isPaused()) return HostBridge.errJson(HostBridge.CODE_PAUSED, "paused")
        val jobId = "run-${UUID.randomUUID().toString().take(8)}"
        eventExecutor.execute {
            if (pythonHost.bootstrapSdk() && !securityGuard.isPaused()) {
                val raw = pythonHost.runTask(jobId, taskId, argsJson, kwargsJson)
                val ok = try { raw != null && JSONObject(raw).optBoolean("ok", false) } catch (_: Exception) { false }
                LogBuffer.log("Task", "run_now id=$jobId task=$taskId ok=$ok")
            }
        }
        return HostBridge.okJson(true)
    }

    internal fun listJobsJson(): String {
        val arr = JSONArray()
        for (job in taskStore.list()) {
            arr.put(job.toPublicJson())
        }
        return HostBridge.okJson(arr)
    }

    internal fun showCustomNotification(specJson: String): String {
        val notifId = SessionNotificationHelper.showCustom(this, specJson)
        return if (notifId != null) HostBridge.okJson(notifId)
        else HostBridge.errJson(HostBridge.CODE_ACTION_FAILED, "notification_failed")
    }

    internal fun cancelCustomNotification(notifId: Int): String {
        SessionNotificationHelper.cancelCustom(this, notifId)
        return HostBridge.okJson(true)
    }

    internal fun setSessionBridgeActions(actions: SessionBridgeActions?) {
        activeSessionActions = actions
    }

    private fun isAuxiliaryProcess(): Boolean {
        val procName = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            am?.runningAppProcesses?.firstOrNull { it.pid == Process.myPid() }?.processName
        } ?: return false
        return procName.endsWith(":python")
    }

    override fun onCreate() {
        super.onCreate()
        if (isAuxiliaryProcess()) return
        // Pre-warm SharedPreferences — triggers async disk load so they're
        // in memory by the time the ViewModel creates managers
        getSharedPreferences("settings", Context.MODE_PRIVATE)
        getSharedPreferences("stats", Context.MODE_PRIVATE)
        getSharedPreferences("module_overrides", Context.MODE_PRIVATE)
        getSharedPreferences("module_runtime", Context.MODE_PRIVATE)
        getSharedPreferences(ModuleEnvStore.PREFS_NAME, Context.MODE_PRIVATE)
        getSharedPreferences(DevModeConfig.PREFS_NAME, Context.MODE_PRIVATE)

        securityGuard = SecurityGuard(this)
        ramPolicy = RamPolicy(this)
        memStore = MemStore()
        confinedStorage = ConfinedStorage.forAndroid(this)
        pythonHost = PythonWorkerClient(
            context = this,
            hostBridgeProvider = { hostBridge },
            isPausedProvider = { securityGuard.isPaused() }
        )
        moduleRuntime = ModuleRuntime(this, securityGuard, pythonHost)
        moduleEnvStore = ModuleEnvStore(this)
        sessionManager = SessionManager()
        serviceBridge = ServiceBridgeHolder(securityGuard)
        devModeConfig = DevModeConfig(this)
        taskStore = TaskStore(this)
        taskScheduler = TaskScheduler(this, taskStore).also { sched ->
            sched.isTasksBlocked = { securityGuard.isTasksBlocked() }
            sched.taskRunner = { jobId, taskId, argsJson, kwargsJson ->
                if (!pythonHost.bootstrapSdk()) {
                    false to "python_unavailable"
                } else {
                    val raw = pythonHost.runTask(jobId, taskId, argsJson, kwargsJson)
                    val ok = try {
                        raw != null && JSONObject(raw).optBoolean("ok", false)
                    } catch (_: Exception) {
                        false
                    }
                    val err = if (ok || raw == null) {
                        if (raw == null) "python_unavailable" else null
                    } else {
                        try {
                            JSONObject(raw).optString("error", "task_error")
                        } catch (_: Exception) {
                            "task_error"
                        }
                    }
                    ok to err
                }
            }
        }
        deviceController = DeviceController(this)
        moduleRuntime.onTasksReloaded = { tasks -> taskScheduler.reconcileDeclaredTasks(tasks) }
        moduleRuntime.onWorkerRespawn = {
            if (securityGuard.isPaused()) {
                false
            } else {
                val cmdMgr = CommandManager(this)
                val sync = moduleRuntime.store.syncDefaultsOnAppUpdate()
                val divergedSdk = com.anonymousx97.rei.module.logBundledSyncResult(sync)
                val ok = pythonHost.bootstrapSdk(divergedSdk)
                if (ok) {
                    moduleRuntime.reloadAll(
                        cmdMgr.getTriggerPrefixes(),
                        cmdMgr.getClosingTrigger(),
                        divergedFiles = sync.diverged
                    )
                }
                ok
            }
        }
        backendExecutor.execute {
            BackupIo.cleanupTempDir(noBackupFilesDir)
            taskScheduler.warmIndex()
        }

        hostBridge = HostBridge(
            securityGuard = securityGuard,
            screenBridge = serviceBridge.screenBridge,
            memStore = memStore,
            confinedStorage = confinedStorage,
            modulePackageAllowed = { modId, pkg -> moduleRuntime.isModulePackageAllowed(modId, pkg) },
            envStore = moduleEnvStore,
            sessionActionsProvider = { activeSessionActions ?: appFallbackActions }
        )

        BotEventBus.addListener { event ->
            if (!securityGuard.isPaused()) {
                taskScheduler.dispatchEvent(
                    "share_received",
                    mapOf("mime" to event.mimeType, "name" to event.displayName, "size" to event.sizeBytes)
                )
            }
            if (!securityGuard.isCommandsBlocked()) {
                val payload = JSONObject()
                    .put("mem_id", event.memId)
                    .put("mime", event.mimeType)
                    .put("name", event.displayName)
                    .put("size", event.sizeBytes)
                    .put("ts", event.timestampMs)
                    .put("uri", event.contentUri ?: JSONObject.NULL)
                    .toString()
                eventExecutor.execute {
                    if (pythonHost.bootstrapSdk()) {
                        moduleRuntime.dispatchEvent("*", event.type, payload)
                        securityGuard.getAllowedApps().forEach { pkg ->
                            if (moduleRuntime.hasEventListeners(pkg, event.type)) {
                                moduleRuntime.dispatchEvent(pkg, event.type, payload)
                            }
                        }
                    }
                }
            }
        }
        if (devModeConfig.isEnabled()) {
            backendExecutor.execute { syncDevModeServer() }
        }

        installCrashMarker()
    }

    internal fun currentNonMemRamBytes(): Long =
        LogBuffer.estimatedBytes() +
            DumpBuffer.estimatedBytes() +
            sessionManager.totalPayloadBytes()

    internal fun currentNonSessionRamBytes(): Long =
        LogBuffer.estimatedBytes() +
            DumpBuffer.estimatedBytes() +
            memStore.totalBytes()

    internal fun currentManagedRamBytes(): Long =
        currentNonSessionRamBytes() + sessionManager.totalPayloadBytes()

    internal fun softRestartPython(globalPrefixes: List<String>, closingTrigger: String): Boolean {
        val sync = moduleRuntime.store.syncDefaultsOnAppUpdate()
        val divergedSdk = com.anonymousx97.rei.module.logBundledSyncResult(sync)
        val ok = pythonHost.reloadSdk(divergedSdk)
        moduleRuntime.reloadAll(globalPrefixes, closingTrigger, divergedFiles = sync.diverged)
        return ok
    }

    internal fun hardRestartPython(globalPrefixes: List<String>, closingTrigger: String): Boolean {
        val sync = moduleRuntime.store.syncDefaultsOnAppUpdate()
        val divergedSdk = com.anonymousx97.rei.module.logBundledSyncResult(sync)
        val ok = pythonHost.hardRestart(divergedSdk)
        moduleRuntime.reloadAll(globalPrefixes, closingTrigger, divergedFiles = sync.diverged)
        return ok
    }

    internal fun evalRepl(code: String): Pair<Boolean, String> {
        moduleRuntime.store.seedAllDefaults()
        if (!pythonHost.bootstrapSdk()) {
            return false to "Python SDK initialization failed"
        }
        return pythonHost.evalRepl(code)
    }

    internal fun sweepAndNotifyExpired() {
        memStore.sweepExpired()
        val expired = sessionManager.sweepExpired()
        for (record in expired) {
            SessionNotificationHelper.showDiscarded(
                this,
                record.session,
                getString(R.string.session_discard_expired)
            )
            LogBuffer.log("RAM", "expired id=${record.session.id.take(8)}")
        }
    }

    internal fun enforceRamQuotasAfterSessionReady(record: SessionRecord) {
        sweepAndNotifyExpired()
        val evictedSmall = sessionManager.evictSmallOverCap(
            maxSmallCount = RamPolicy.SMALL_ITEM_MAX_COUNT,
            isLarge = { bytes -> ramPolicy.isLargePayload(bytes) }
        )
        for (ev in evictedSmall) {
            SessionNotificationHelper.showDiscarded(
                this,
                ev.session,
                getString(R.string.session_discard_count_cap)
            )
            LogBuffer.log("RAM", "evict_count id=${ev.session.id.take(8)}")
        }
        val globalCap = ramPolicy.getMaxRamBytes()
        val globalExt = currentNonSessionRamBytes()
        if (globalExt + sessionManager.totalPayloadBytes() > globalCap) {
            // Reclaim ephemeral media cache first only if needed after expired sweeps? No, drop oldest ready sessions with notice.
            val evictedGlobal = sessionManager.evictOverGlobalQuota(globalCap, globalExt)
            for (ev in evictedGlobal) {
                SessionNotificationHelper.showDiscarded(
                    this,
                    ev.session,
                    getString(R.string.session_discard_global_quota)
                )
                LogBuffer.log("RAM", "evict_global id=${ev.session.id.take(8)}")
            }
            if (currentManagedRamBytes() > globalCap) {
                memStore.trimToBytes((globalCap - currentNonMemRamBytes()).coerceAtLeast(0L))
            }
        }
    }

    internal fun handleScreenLockCleanup() {
        if (!::ramPolicy.isInitialized || !ramPolicy.isClearOnLockEnabled()) return
        val discarded = sessionManager.discardReady()
        for (rec in discarded) {
            SessionNotificationHelper.showDiscarded(
                this,
                rec.session,
                getString(R.string.session_discard_screen_lock)
            )
        }
        memStore.clear()
        DumpBuffer.clear()
        LogBuffer.log("RAM", "screen_lock cleanup count=${discarded.size}")
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::sessionManager.isInitialized) return
        val severe = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        val moderate = severe ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (!moderate) return

        val discarded = if (severe) {
            sessionManager.discardReady()
        } else {
            sessionManager.discardReady { ramPolicy.isLargePayload(it.payloadBytes) }
        }
        for (rec in discarded) {
            SessionNotificationHelper.showDiscarded(
                this,
                rec.session,
                getString(R.string.session_discard_low_memory)
            )
        }
        memStore.clear()
        if (severe) {
            DumpBuffer.clear()
            backendExecutor.execute { pythonHost.collectGarbage() }
        }
        LogBuffer.log("RAM", "onTrimMemory level=$level discarded=${discarded.size}")
    }

    internal fun syncDevModeServer() = synchronized(devLock) {
        val shouldRun = devModeConfig.isEnabled()
        val current = devModeServer
        if (!shouldRun) {
            devModeServer = null
            current?.close()
            return@synchronized
        }
        if (current != null && current.isRunning()) {
            return@synchronized
        }
        current?.close()
        val commandManager = CommandManager(this)
        val server = DevModeServer(
            port = devModeConfig.getPort(),
            tokenProvider = { devModeConfig.getOrCreateToken() },
            handler = object : DevModeHandler {
                override fun eval(code: String): Pair<Boolean, String> = evalRepl(code)

                override fun dump(): Triple<Boolean, Int, String> = serviceBridge.dumpAndRead()

                override fun pushModule(fileName: String, bytes: ByteArray): ModuleInstallResult =
                    moduleRuntime.store.installFromStream(bytes.inputStream(), fileName)

                override fun onModuleInstalled(moduleId: String) {
                    moduleRuntime.onModuleInstalled(moduleId, commandManager.getTriggerPrefix())
                }

                override fun reload(moduleId: String?) {
                    val prefix = commandManager.getTriggerPrefix()
                    if (moduleId != null) {
                        moduleRuntime.reloadModule(moduleId, prefix)
                    } else {
                        moduleRuntime.reloadAll(prefix)
                    }
                }

                override fun toggle(moduleId: String, enabled: Boolean): Boolean {
                    val exists = moduleRuntime.store.getModule(moduleId) != null
                    if (!exists) return false
                    moduleRuntime.setModuleEnabled(moduleId, enabled, commandManager.getTriggerPrefix())
                    return true
                }

                override fun logs(clear: Boolean): Pair<Int, String> {
                    val count = LogBuffer.size()
                    val dump = LogBuffer.dump()
                    if (clear) LogBuffer.clear()
                    return count to dump
                }

                override fun execGlobalAction(actionId: Int): Boolean =
                    serviceBridge.screenBridge.globalAction(actionId)

                override fun execNodeAction(ref: Int, actionId: Int, args: Map<String, Any?>?): Boolean =
                    serviceBridge.screenBridge.nodeAction(ref, actionId, args)

                override fun execGesture(spec: GestureSpec): Boolean =
                    serviceBridge.screenBridge.gesture(spec)
            }
        )
        if (server.start()) {
            devModeServer = server
        } else {
            server.close()
            devModeServer = null
        }
    }

    internal fun activeDevModePort(): Int? = synchronized(devLock) {
        devModeServer?.takeIf { it.isRunning() }?.boundPort
    }

    internal fun isDumpHelperNotifEnabled(): Boolean = try {
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getBoolean(PREF_DUMP_HELPER_NOTIF, false)
    } catch (_: Exception) {
        false
    }

    internal fun setDumpHelperNotifEnabled(enabled: Boolean) {
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_DUMP_HELPER_NOTIF, enabled).apply()
        if (enabled) {
            SessionNotificationHelper.showDumpHelper(this)
        } else {
            SessionNotificationHelper.cancelDumpHelper(this)
        }
    }

    /**
     * Records every uncaught exception in this (shared) process before the platform kills it,
     * so the Dashboard can tell the user the service died and offer a one-tap re-enable.
     */
    private fun installCrashMarker() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                Log.e(TAG, "uncaught exception on thread " + thread.name, throwable)
                getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .edit().putLong(PREF_SERVICE_DIED_AT, System.currentTimeMillis()).apply()
            } catch (_: Exception) {
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }
}
