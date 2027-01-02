package com.anonymousx97.rei.service.assistant.session

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import com.anonymousx97.rei.R
import com.anonymousx97.rei.ReiApp
import com.anonymousx97.rei.manager.RamPolicy
import com.anonymousx97.rei.manager.SecurityGuard
import com.anonymousx97.rei.manager.StatsManager
import com.anonymousx97.rei.module.ModuleCommandMatch
import com.anonymousx97.rei.module.ModuleLimits
import com.anonymousx97.rei.module.ModuleRuntime
import com.anonymousx97.rei.py.HostBridge
import com.anonymousx97.rei.service.ContextOverlay
import com.anonymousx97.rei.service.FloatingPillOverlay
import com.anonymousx97.rei.service.LeaseWatchdog
import com.anonymousx97.rei.service.PromptOverlay
import com.anonymousx97.rei.service.overlay.PluginOverlayHost
import com.anonymousx97.rei.service.ScreenBridge
import com.anonymousx97.rei.service.ScreenSnapshot
import com.anonymousx97.rei.service.SnapshotBounds
import com.anonymousx97.rei.service.assistant.NodeInputHelper
import com.anonymousx97.rei.service.assistant.TextEditor
import com.anonymousx97.rei.service.assistant.safeRecycle
import com.anonymousx97.rei.session.AppAdapterHost
import com.anonymousx97.rei.session.BotSession
import com.anonymousx97.rei.session.CapturedContext
import com.anonymousx97.rei.session.ChatFingerprint
import com.anonymousx97.rei.session.ChatFingerprintMatcher
import com.anonymousx97.rei.session.ChatSnapshotData
import com.anonymousx97.rei.session.ContextMatch
import com.anonymousx97.rei.session.ContextMatchResult
import com.anonymousx97.rei.session.SessionLiveState
import com.anonymousx97.rei.session.SessionManager
import com.anonymousx97.rei.session.SessionNotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

internal enum class InsertOutcome {
    INSERTED,
    MISMATCH,
    WRITE_FAILED
}

/**
 * Shared context, lifecycle timers, adapter capture, and deferred-notification helpers
 * used by the cohesive session/command runners under `service/assistant/session/`.
 */
internal class SessionContextOps(
    val service: AccessibilityService,
    val app: ReiApp,
    val securityGuard: SecurityGuard,
    val moduleRuntime: ModuleRuntime,
    val sessionManager: SessionManager,
    val appAdapterHost: AppAdapterHost,
    val statsManager: StatsManager,
    val screenBridge: ScreenBridge,
    val handler: Handler,
    val serviceScope: CoroutineScope,
    val uiWriteMutex: Mutex,
    val activeSessionJobs: ConcurrentHashMap<String, Job>,
    val nodes: NodeInputHelper,
    val editor: TextEditor,
    val contextOverlay: ContextOverlay,
    val promptOverlay: PromptOverlay,
    val floatingPillOverlay: FloatingPillOverlay,
    val pluginOverlayHost: PluginOverlayHost,
    val leaseWatchdog: LeaseWatchdog,
    val isDestroyed: () -> Boolean,
    val showToast: suspend (String) -> Unit,
    val performHapticFeedback: (Int) -> Unit,
    val onUpdateTriggers: () -> Unit
) {
    companion object {
        const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        const val SHADE_DISMISS_INITIAL_DELAY_MS = 250L
        const val SHADE_DISMISS_POLL_MS = 100L
        const val SHADE_DISMISS_MAX_WAIT_MS = 750L
        const val MAX_REPLY_SCROLL_BUDGET_MS = 3_000L
        const val REPLY_ATTACH_RESERVE_MS = 600L
    }

    private var expiryRunnable: Runnable? = null
    private var liveCheckJob: Job? = null

    fun getModuleReplyLookupMaxMs(moduleId: String): Long =
        ModuleLimits.DEFAULT_REPLY_LOOKUP_MAX_MS

    fun captureAdapterData(
        packageName: String?,
        moduleId: String?,
        preCaptured: ScreenSnapshot? = null
    ): ChatSnapshotData {
        if (packageName.isNullOrBlank()) {
            return ChatSnapshotData(CapturedContext(ChatFingerprint.generic("")))
        }
        return appAdapterHost.captureContext(
            packageName = packageName,
            moduleId = moduleId,
            preCaptured = preCaptured
        )
    }

    fun capturePassiveContext(packageName: String?, moduleId: String?): CapturedContext =
        captureAdapterData(packageName, moduleId).context

    suspend fun verifyInsertContextMatch(
        session: BotSession,
        currentData: ChatSnapshotData
    ): ContextMatchResult {
        val currentFingerprint = currentData.context.fingerprint
        if (session.fingerprint.hasStructure) {
            return ChatFingerprintMatcher.compareDetailed(
                origin = session.fingerprint,
                current = currentFingerprint
            )
        }
        val (windowId, curSourceId) = withContext(Dispatchers.Main) {
            val target = nodes.findInsertTarget(session, currentData.inputViewId)
                ?: return@withContext (-1 to null)
            try {
                val wId = try { target.windowId } catch (_: Exception) { -1 }
                wId to nodes.sourceId(target)
            } finally {
                target.safeRecycle()
            }
        }
        return ChatFingerprintMatcher.compareDetailed(
            origin = session.fingerprint,
            current = currentFingerprint,
            originWindowId = session.originWindowId,
            currentWindowId = windowId,
            originSourceId = session.originSourceId,
            currentSourceId = curSourceId
        )
    }

    suspend fun dismissNotificationShadeAndWait() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || isDestroyed()) return
        val dismissed = try {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } catch (_: Exception) {
            false
        }
        if (!dismissed) return
        val deadline = SystemClock.elapsedRealtime() + SHADE_DISMISS_MAX_WAIT_MS
        delay(SHADE_DISMISS_INITIAL_DELAY_MS)
        while (!isDestroyed() && !securityGuard.isPaused()) {
            val activePkg = nodes.readActiveWindowPackage()
            if (activePkg != null && activePkg != SYSTEM_UI_PACKAGE) return
            if (SystemClock.elapsedRealtime() >= deadline) return
            delay(SHADE_DISMISS_POLL_MS)
        }
    }

    fun buildCtxJson(
        created: BotSession,
        match: ModuleCommandMatch,
        sourcePkg: String,
        argsText: String,
        rawText: String,
        before: String,
        after: String,
        photoBounds: SnapshotBounds?,
        originDump: ScreenSnapshot?
    ): String {
        val replyObj: Any = created.replyMetaJson?.let {
            try { JSONObject(it) } catch (_: Exception) { JSONObject.NULL }
        } ?: JSONObject.NULL
        val boundsObj: Any = photoBounds?.let { b ->
            JSONObject()
                .put("left", b.left)
                .put("top", b.top)
                .put("right", b.right)
                .put("bottom", b.bottom)
        } ?: JSONObject.NULL
        val chatObj = JSONObject()
            .put("structured", created.fingerprint.hasStructure)
            .put("key", created.fingerprint.key ?: JSONObject.NULL)
            .put("kind", created.fingerprint.kind ?: JSONObject.NULL)
            .put("subtitle", created.fingerprint.subtitle ?: JSONObject.NULL)
            .put("subtitle_is_list", created.fingerprint.subtitleIsList)
            .put("has_pfp", created.fingerprint.hasPfp)
            .put("photo_bounds", boundsObj)
        val appName = try {
            val info = service.packageManager.getApplicationInfo(sourcePkg, 0)
            service.packageManager.getApplicationLabel(info).toString().ifBlank { sourcePkg }
        } catch (_: Exception) {
            sourcePkg
        }
        return JSONObject()
            .put("id", created.id)
            .put("package", sourcePkg)
            .put("app_name", appName)
            .put("cmd", match.commandName)
            .put("prefix", match.prefix)
            .put("suffix", match.suffix ?: JSONObject.NULL)
            .put("text", argsText)
            .put("raw", rawText)
            .put("before", before)
            .put("after", after)
            .put("chat", chatObj)
            .put("reply", replyObj)
            .put("is_reply", created.hasReplyContext)
            .put("dump", originDump?.let { HostBridge.encodeSnapshot(it, includeRef = true) } ?: JSONObject.NULL)
            .toString()
    }

    fun spawnDeferredNotification(
        origin: BotSession,
        output: String,
        bodyRes: Int = R.string.session_notif_body,
        bodyText: String? = null,
        allowSendAction: Boolean = false
    ): String? {
        val notifSession = sessionManager.createSession(
            moduleId = origin.moduleId,
            commandName = origin.commandName,
            trigger = origin.trigger,
            originPackage = origin.originPackage,
            originWindowId = origin.originWindowId,
            originSourceId = origin.originSourceId,
            fingerprint = origin.fingerprint,
            replyKey = origin.replyKey,
            replyMetaJson = origin.replyMetaJson,
            parentSessionId = origin.id,
            allowSendAction = allowSendAction
        )
        val payloadBytes = RamPolicy.estimateStringBytes(output)
        val expiresAtMs = if (app.ramPolicy.isLargePayload(payloadBytes)) {
            System.currentTimeMillis() + RamPolicy.LARGE_DATA_TTL_MS
        } else {
            null
        }
        val ready = sessionManager.markReady(
            sessionId = notifSession.id,
            resultText = output,
            expiresAtMs = expiresAtMs,
            payloadBytes = payloadBytes
        ) ?: run {
            sessionManager.discard(notifSession.id)
            return null
        }
        if (securityGuard.isDeferredNotificationsEnabled()) {
            SessionNotificationHelper.showDeferred(
                context = service.applicationContext,
                session = notifSession,
                bodyRes = bodyRes,
                bodyText = bodyText,
                allowSendAction = allowSendAction
            )
        }
        app.enforceRamQuotasAfterSessionReady(ready)
        scheduleNextExpirySweep()
        return if (sessionManager.get(notifSession.id) != null) notifSession.id else null
    }

    fun deferSendNotification(session: BotSession, output: String, reason: String) {
        val (bodyRes, bodyText) = when (reason) {
            "send_rejected" -> R.string.session_notif_body_send_rejected to null
            "context_mismatch" -> R.string.session_notif_body_send_context to null
            "draft_remaining", "input_changed" -> R.string.session_notif_body_send_draft to null
            else -> R.string.session_notif_body_send_failed to
                service.getString(R.string.session_notif_body_send_failed, reason)
        }
        spawnDeferredNotification(
            origin = session,
            output = output,
            bodyRes = bodyRes,
            bodyText = bodyText,
            allowSendAction = true
        )
    }

    fun markLiveSessionDone(sessionId: String, live: SessionLiveState?) {
        live?.markedDone?.set(true)
        floatingPillOverlay.dismissDisplay(sessionId)
    }

    fun cancelActiveInsertJobs() {
        val keys = activeSessionJobs.keys.filter { it.startsWith("insert:") }
        for (key in keys) activeSessionJobs.remove(key)?.cancel()
    }

    fun scheduleLiveContextRefresh(packageName: String) {
        if (liveCheckJob?.isActive == true) return
        liveCheckJob = serviceScope.launch {
            if (isDestroyed() || securityGuard.isPaused()) return@launch
            val states = sessionManager.liveStatesForPackage(packageName)
            if (states.isEmpty()) return@launch
            val cur = capturePassiveContext(packageName, moduleId = null)
            for (state in states) {
                val res = ChatFingerprintMatcher.compare(state.fingerprint, cur.fingerprint)
                state.contextChanged.set(res != ContextMatch.STRONG)
            }
        }
    }

    fun scheduleNextExpirySweep() {
        expiryRunnable?.let { handler.removeCallbacks(it) }
        expiryRunnable = null
        if (isDestroyed()) return
        val delayMs = sessionManager.nextExpiryDelayMs() ?: return
        val runnable = Runnable {
            expiryRunnable = null
            if (!isDestroyed()) {
                app.sweepAndNotifyExpired()
                scheduleNextExpirySweep()
            }
        }
        expiryRunnable = runnable
        handler.postDelayed(runnable, delayMs.coerceAtLeast(250L))
    }

    fun cancelTimers() {
        expiryRunnable?.let { handler.removeCallbacks(it) }
        expiryRunnable = null
        liveCheckJob?.cancel()
    }
}
