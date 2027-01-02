package com.anonymousx97.rei.service.assistant.session

import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityNodeInfo
import com.anonymousx97.rei.R
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.manager.RamPolicy
import com.anonymousx97.rei.module.ModuleCommandMatch
import com.anonymousx97.rei.module.ModuleCommandResult
import com.anonymousx97.rei.service.SnapshotOptions
import com.anonymousx97.rei.service.assistant.safeRecycle
import com.anonymousx97.rei.session.BotSession
import com.anonymousx97.rei.session.SessionLiveState
import com.anonymousx97.rei.session.SessionNotificationHelper
import com.anonymousx97.rei.session.SessionStatus
import com.anonymousx97.rei.session.TriggerSpanMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Executes static-trigger and dynamic-span Python plugin/built-in commands inside
 * `serviceScope`, handling origin capture, auto-clearing, working pill, and deferred results.
 */
internal class ModuleCommandRunner(
    private val ctx: SessionContextOps,
    private val insertOps: SessionInsertOps,
    private val isAllowedForNode: (AccessibilityNodeInfo, builtInId: String?, moduleId: String?) -> Boolean
) {
    fun handleModuleCommand(
        precedingText: String,
        match: ModuleCommandMatch,
        sourcePkg: String,
        originWindowId: Int,
        originSourceId: String
    ) {
        val jobKey = UUID.randomUUID().toString()
        val job = ctx.serviceScope.launch {
            var session: BotSession? = null
            try {
                if (!ctx.moduleRuntime.isModulePackageAllowed(match.moduleId, sourcePkg)) {
                    LogBuffer.log("Cmd", "denied mod=${match.moduleId} cmd=${match.commandName} pkg=$sourcePkg paused=${ctx.securityGuard.isPaused()}")
                    return@launch
                }
                LogBuffer.log("Cmd", "run mod=${match.moduleId} cmd=${match.commandName} trig=${match.trigger}${match.suffix ?: ""} mode=${match.matchMode} autoClear=${match.autoClear} pkg=$sourcePkg")
                val originData = ctx.captureAdapterData(sourcePkg, match.moduleId)
                val originContext = originData.context
                val created = ctx.sessionManager.createSession(
                    moduleId = match.moduleId,
                    commandName = match.commandName,
                    trigger = match.trigger,
                    originPackage = sourcePkg,
                    originWindowId = originWindowId,
                    originSourceId = originSourceId,
                    fingerprint = originContext.fingerprint,
                    replyKey = originContext.replyKey,
                    replyMetaJson = originContext.replyMetaJson
                )
                session = created
                LogBuffer.log("Session", "start id=${created.id.take(8)} mod=${match.moduleId} cmd=${match.commandName} kind=${created.fingerprint.kind ?: "none"} hasReply=${created.hasReplyContext} hasPfp=${created.fingerprint.hasPfp}")
                val ctxJson = ctx.buildCtxJson(created, match, sourcePkg, precedingText, precedingText, precedingText, "", originData.regionBounds, null)
                when (val result = ctx.moduleRuntime.executeCommandSuspend(match.cmdId, match.moduleId, ctxJson)) {
                    is ModuleCommandResult.Blocked -> ctx.sessionManager.discard(created.id)
                    is ModuleCommandResult.Failed -> {
                        ctx.sessionManager.discard(created.id)
                        ctx.performHapticFeedback(HapticFeedbackConstants.REJECT)
                        val msgRes = if (result.autoPaused) R.string.toast_module_auto_paused else R.string.toast_module_failed
                        ctx.showToast(if (result.autoPaused) ctx.service.getString(msgRes) else "${ctx.service.getString(msgRes)} (${result.reason})")
                        if (result.autoPaused) ctx.handler.post { if (!ctx.isDestroyed()) ctx.onUpdateTriggers() }
                    }
                    is ModuleCommandResult.Output -> {
                        val output = result.text ?: run {
                            ctx.sessionManager.discard(created.id)
                            return@launch
                        }
                        ctx.uiWriteMutex.withLock {
                            if (ctx.isDestroyed() || ctx.securityGuard.isPaused() ||
                                !ctx.moduleRuntime.isModulePackageAllowed(match.moduleId, sourcePkg)
                            ) {
                                ctx.sessionManager.discard(created.id)
                                return@withLock
                            }
                            val currentContext = ctx.capturePassiveContext(ctx.nodes.readActiveWindowPackage(), match.moduleId)
                            if (insertOps.tryWriteIfStrong(created, currentContext, output)) {
                                ctx.sessionManager.discard(created.id)
                                ctx.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                ctx.statsManager.recordUsage(match.commandName)
                            } else {
                                val payloadBytes = RamPolicy.estimateStringBytes(output)
                                val expiresAtMs = if (ctx.app.ramPolicy.isLargePayload(payloadBytes)) {
                                    System.currentTimeMillis() + RamPolicy.LARGE_DATA_TTL_MS
                                } else null
                                val ready = ctx.sessionManager.markReady(created.id, output, expiresAtMs, payloadBytes)
                                if (ready != null) {
                                    if (ctx.securityGuard.isDeferredNotificationsEnabled()) {
                                        SessionNotificationHelper.showDeferred(ctx.service.applicationContext, created)
                                    }
                                    LogBuffer.log("Session", "deferred id=${created.id.take(8)} mod=${match.moduleId} bytes=$payloadBytes ttl=${expiresAtMs != null}")
                                    ctx.app.enforceRamQuotasAfterSessionReady(ready)
                                    ctx.scheduleNextExpirySweep()
                                    if (ctx.sessionManager.get(created.id) != null) {
                                        ctx.showToast(ctx.service.getString(R.string.toast_session_deferred))
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                session?.let { if (ctx.sessionManager.get(it.id)?.status == SessionStatus.RUNNING) ctx.sessionManager.discard(it.id) }
                throw e
            } catch (e: Exception) {
                session?.let { if (ctx.sessionManager.get(it.id)?.status == SessionStatus.RUNNING) ctx.sessionManager.discard(it.id) }
                LogBuffer.log("Modules", "dispatch failed id=${match.moduleId} (${e.javaClass.simpleName})")
                ctx.showToast(ctx.service.getString(R.string.toast_module_failed))
            }
        }
        ctx.activeSessionJobs[jobKey] = job
        job.invokeOnCompletion { ctx.activeSessionJobs.remove(jobKey, job) }
    }

    fun handleDynamicModuleCommand(
        initialFieldText: String,
        match: ModuleCommandMatch,
        sourcePkg: String,
        originWindowId: Int,
        originSourceId: String,
        source: AccessibilityNodeInfo
    ) {
        val span = match.span ?: run {
            source.safeRecycle()
            return
        }
        val jobKey = UUID.randomUUID().toString()
        val job = ctx.serviceScope.launch {
            var session: BotSession? = null
            var liveState: SessionLiveState? = null
            try {
                if (!ctx.moduleRuntime.isModulePackageAllowed(match.moduleId, sourcePkg)) {
                    LogBuffer.log("Cmd", "denied mod=${match.moduleId} cmd=${match.commandName} pkg=$sourcePkg paused=${ctx.securityGuard.isPaused()}")
                    return@launch
                }
                LogBuffer.log("Cmd", "run mod=${match.moduleId} cmd=${match.commandName} trig=${match.trigger}${match.suffix ?: ""} mode=${match.matchMode} autoClear=${match.autoClear} pkg=$sourcePkg")
                val originDump = ctx.screenBridge.snapshot(
                    SnapshotOptions(raw = false, tree = false),
                    packageAllowedOverride = { pkg ->
                        !ctx.isDestroyed() && pkg == sourcePkg && ctx.moduleRuntime.isModulePackageAllowed(match.moduleId, pkg)
                    }
                )
                val originData = ctx.captureAdapterData(sourcePkg, match.moduleId, preCaptured = originDump)
                val originContext = originData.context
                val created = ctx.sessionManager.createSession(
                    moduleId = match.moduleId,
                    commandName = match.commandName,
                    trigger = match.trigger,
                    originPackage = sourcePkg,
                    originWindowId = originWindowId,
                    originSourceId = originSourceId,
                    fingerprint = originContext.fingerprint,
                    replyKey = originContext.replyKey,
                    replyMetaJson = originContext.replyMetaJson
                )
                session = created

                var expectedText = initialFieldText
                var autoCleared = false
                if (match.autoClear) {
                    val (stripped, _) = TriggerSpanMatcher.stripSpan(span.before, span.after)
                    val clearedOk = withContext(Dispatchers.Main) {
                        if (ctx.isDestroyed() || !isAllowedForNode(source, null, match.moduleId)) false
                        else ctx.editor.replaceText(source, stripped, moduleId = match.moduleId, logCtx = "clr:${created.id.take(8)}")
                    }
                    if (clearedOk) {
                        expectedText = stripped
                        autoCleared = true
                    }
                }
                val state = SessionLiveState(
                    sessionId = created.id,
                    originPackage = sourcePkg,
                    fingerprint = created.fingerprint,
                    originBefore = span.before,
                    originAfter = span.after,
                    expectedInputText = expectedText,
                    autoCleared = autoCleared
                )
                liveState = state
                ctx.sessionManager.registerLiveState(state)

                val ctxJson = ctx.buildCtxJson(created, match, sourcePkg, span.argsText, span.raw, span.before, span.after, originData.regionBounds, originDump)
                when (val result = ctx.moduleRuntime.executeCommandSuspend(match.cmdId, match.moduleId, ctxJson)) {
                    is ModuleCommandResult.Blocked -> LogBuffer.log("Cmd", "blocked mod=${match.moduleId} cmd=${match.commandName}")
                    is ModuleCommandResult.Failed -> {
                        LogBuffer.log("Cmd", "failed mod=${match.moduleId} cmd=${match.commandName} reason=${result.reason} autoPaused=${result.autoPaused}")
                        ctx.performHapticFeedback(HapticFeedbackConstants.REJECT)
                        val msgRes = if (result.autoPaused) R.string.toast_module_auto_paused else R.string.toast_module_failed
                        ctx.showToast(if (result.autoPaused) ctx.service.getString(msgRes) else "${ctx.service.getString(msgRes)} (${result.reason})")
                        if (result.autoPaused) ctx.handler.post { if (!ctx.isDestroyed()) ctx.onUpdateTriggers() }
                    }
                    is ModuleCommandResult.Output -> {
                        LogBuffer.log("Cmd", "done mod=${match.moduleId} cmd=${match.commandName} acted=${result.acted} hasReturn=${result.text != null}")
                        val returned = result.text
                        if (!state.calledAction.get() && !state.markedDone.get() && returned != null) {
                            insertOps.performCtxInsert(created.id, match.moduleId, returned, clearInput = false, markDone = true)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogBuffer.log("Modules", "dynamic dispatch failed id=${match.moduleId} (${e.javaClass.simpleName})")
                ctx.showToast(ctx.service.getString(R.string.toast_module_failed))
            } finally {
                liveState?.markedDone?.set(true)
                session?.let { created ->
                    ctx.floatingPillOverlay.dismissDisplay(created.id)
                    ctx.pluginOverlayHost.dismissByOwner(created.id)
                    if (ctx.sessionManager.get(created.id)?.status == SessionStatus.RUNNING) {
                        ctx.sessionManager.discard(created.id)
                    }
                }
                liveState?.let { ctx.sessionManager.removeLiveState(it.sessionId) }
                withContext(NonCancellable + Dispatchers.Main) { ctx.editor.recycleIfUnowned(source) }
            }
        }
        ctx.activeSessionJobs[jobKey] = job
        job.invokeOnCompletion { ctx.activeSessionJobs.remove(jobKey, job) }
    }
}
