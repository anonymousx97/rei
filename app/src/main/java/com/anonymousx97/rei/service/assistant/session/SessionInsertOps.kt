package com.anonymousx97.rei.service.assistant.session

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import com.anonymousx97.rei.R
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.service.ContextOverlay
import com.anonymousx97.rei.service.assistant.PromptAnchorResolver
import com.anonymousx97.rei.service.assistant.safeRecycle
import com.anonymousx97.rei.session.BotSession
import com.anonymousx97.rei.session.CapturedContext
import com.anonymousx97.rei.session.ChatFingerprintMatcher
import com.anonymousx97.rei.session.ContextMatch
import com.anonymousx97.rei.session.InputSafetyHelper
import com.anonymousx97.rei.session.SessionNotificationHelper
import com.anonymousx97.rei.session.SessionTextHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Deferred and live `ctx.insert()` flows enforcing `STRONG` chat match, Pause, Allowlist,
 * `!isPassword`, unchanged input, and optional reply re-attachment before writing.
 */
internal class SessionInsertOps(private val ctx: SessionContextOps) {

    fun handleSessionInsert(sessionId: String, dismissShade: Boolean = true): Boolean {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return false
        ctx.app.sweepAndNotifyExpired()
        val ready = ctx.sessionManager.getReadyResult(sessionId) ?: return false
        val session = ready.first
        if (!ctx.moduleRuntime.isModulePackageAllowed(session.moduleId, session.originPackage)) {
            ctx.serviceScope.launch { ctx.showToast(ctx.service.getString(R.string.toast_app_not_allowed)) }
            return true
        }
        val jobKey = "insert:$sessionId"
        if (ctx.activeSessionJobs.containsKey(jobKey)) return true
        val job = ctx.serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                ctx.uiWriteMutex.withLock {
                    if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withLock
                    ctx.app.sweepAndNotifyExpired()
                    val liveReady = ctx.sessionManager.getReadyResult(sessionId) ?: return@withLock
                    val liveSession = liveReady.first
                    val liveText = liveReady.second
                    if (!ctx.moduleRuntime.isModulePackageAllowed(liveSession.moduleId, liveSession.originPackage)) {
                        ctx.showToast(ctx.service.getString(R.string.toast_app_not_allowed))
                        return@withLock
                    }
                    if (dismissShade) {
                        ctx.dismissNotificationShadeAndWait()
                        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withLock
                    }
                    var initialData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), liveSession.moduleId)
                    var initialResult = ctx.verifyInsertContextMatch(liveSession, initialData)
                    if (initialResult.match != ContextMatch.STRONG &&
                        initialResult.reason == "key" &&
                        initialData.context.fingerprint.key == null &&
                        !ctx.isDestroyed() && !ctx.securityGuard.isPaused()
                    ) {
                        delay(SessionContextOps.SHADE_DISMISS_INITIAL_DELAY_MS)
                        if (!ctx.isDestroyed() && !ctx.securityGuard.isPaused()) {
                            initialData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), liveSession.moduleId)
                            initialResult = ctx.verifyInsertContextMatch(liveSession, initialData)
                        }
                    }
                    val curFp = initialData.context.fingerprint
                    val extra = if (initialResult.match != ContextMatch.STRONG) {
                        " curKey=${curFp.key != null} curStruct=${curFp.hasStructure} curKind=${curFp.kind ?: "none"}"
                    } else ""
                    LogBuffer.log(
                        "Session",
                        "insert match=${initialResult.match.name} reason=${initialResult.reason} id=${liveSession.id.take(8)} hasReply=${liveSession.hasReplyContext} hasPfp=${curFp.hasPfp}$extra"
                    )
                    if (initialResult.match != ContextMatch.STRONG) {
                        ctx.showToast(ctx.service.getString(R.string.toast_session_context_mismatch))
                        return@withLock
                    }
                    executeSingleInsertFlow(liveSession, liveText, initialData.inputViewId, liveSession.trigger, null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!ctx.isDestroyed() && !ctx.securityGuard.isPaused()) {
                    ctx.showToast(ctx.service.getString(R.string.toast_session_open_original))
                }
            }
        }
        if (ctx.activeSessionJobs.putIfAbsent(jobKey, job) != null) {
            job.cancel()
            return true
        }
        job.invokeOnCompletion { ctx.activeSessionJobs.remove(jobKey, job) }
        job.start()
        return true
    }

    suspend fun executeSingleInsertFlow(
        liveSession: BotSession,
        liveText: String,
        initialInputViewId: String?,
        triggerToStrip: String,
        partialCount: Int?
    ): InsertOutcome {
        var replyWarningRes: Int? = null
        var contextLost = false
        val outcome: InsertOutcome
        val insertDeadlineMs = SystemClock.elapsedRealtime() + ContextOverlay.WATCHDOG_MS
        val overlayAnchor = PromptAnchorResolver.resolve(ctx.service, ctx.screenBridge, null, liveSession.originPackage)
        withContext(Dispatchers.Main) {
            ctx.contextOverlay.show(ctx.service.getString(R.string.overlay_finding_context), overlayAnchor)
        }
        try {
            if (!liveSession.replyMetaJson.isNullOrBlank()) {
                val remainingMs = (insertDeadlineMs - SessionContextOps.REPLY_ATTACH_RESERVE_MS - SystemClock.elapsedRealtime())
                    .coerceAtLeast(0L)
                val budgetMs = minOf(
                    ctx.getModuleReplyLookupMaxMs(liveSession.moduleId),
                    SessionContextOps.MAX_REPLY_SCROLL_BUDGET_MS,
                    remainingMs
                )
                val tag = ctx.appAdapterHost.beforeInsert(liveSession, budgetMs)
                LogBuffer.log("Session", "reply id=${liveSession.id.take(8)} reason=$tag")
                when (tag) {
                    "attached", "already_attached" -> Unit
                    "context_lost" -> contextLost = true
                    "warn:conflict" -> replyWarningRes = R.string.toast_session_reply_conflict
                    "warn:ambiguous" -> replyWarningRes = R.string.toast_session_reply_ambiguous
                    "warn:attach_failed" -> replyWarningRes = R.string.toast_session_reply_attach_failed
                    else -> replyWarningRes = R.string.toast_session_reply_not_found
                }
            }
            outcome = if (contextLost) {
                InsertOutcome.MISMATCH
            } else {
                if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return InsertOutcome.MISMATCH
                insertNonDestructively(liveSession, liveText, initialInputViewId, triggerToStrip)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                ctx.contextOverlay.dismiss()
                ctx.promptOverlay.dismiss()
            }
        }
        LogBuffer.log("Session", "insert_done id=${liveSession.id.take(8)} outcome=${outcome.name} hasWarn=${replyWarningRes != null}")
        when (outcome) {
            InsertOutcome.INSERTED -> {
                ctx.sessionManager.discard(liveSession.id)
                SessionNotificationHelper.cancel(ctx.service.applicationContext, liveSession.notificationId)
                ctx.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                ctx.statsManager.recordUsage(liveSession.commandName)
                if (partialCount != null) ctx.showToast(ctx.service.getString(R.string.toast_fg_partial, partialCount))
                else replyWarningRes?.let { ctx.showToast(ctx.service.getString(it)) }
            }
            InsertOutcome.MISMATCH -> if (!ctx.isDestroyed() && !ctx.securityGuard.isPaused()) {
                ctx.showToast(ctx.service.getString(R.string.toast_session_context_mismatch))
            }
            InsertOutcome.WRITE_FAILED -> if (!ctx.isDestroyed() && !ctx.securityGuard.isPaused()) {
                ctx.showToast(ctx.service.getString(R.string.toast_replace_failed))
            }
        }
        return outcome
    }

    suspend fun tryWriteIfStrong(session: BotSession, currentContext: CapturedContext, output: String): Boolean =
        withContext(Dispatchers.IO) {
            val shortId = session.id.take(8)
            if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withContext false
            val target = ctx.nodes.findFocusedEditableSource() ?: run {
                LogBuffer.log("Session", "defer id=$shortId reason=no_focus")
                return@withContext false
            }
            try {
                if (target.isPassword || !target.isEditable ||
                    !ctx.moduleRuntime.isModulePackageAllowed(session.moduleId, target.packageName?.toString())
                ) {
                    LogBuffer.log("Session", "defer id=$shortId reason=target_disallowed")
                    return@withContext false
                }
                val currentWindowId = try { target.windowId } catch (_: Exception) { -1 }
                val currentSourceId = ctx.nodes.sourceId(target)
                val result = ChatFingerprintMatcher.compareDetailed(
                    origin = session.fingerprint,
                    current = currentContext.fingerprint,
                    originWindowId = session.originWindowId,
                    currentWindowId = currentWindowId,
                    originSourceId = session.originSourceId,
                    currentSourceId = currentSourceId
                )
                LogBuffer.log("Session", "match=${result.match.name} reason=${result.reason} id=$shortId kind=${session.fingerprint.kind ?: "none"} hasReply=${session.hasReplyContext}")
                if (result.match != ContextMatch.STRONG) return@withContext false
                val showingHint = ctx.nodes.isShowingHint(target)
                val currentText = ctx.nodes.effectiveInputText(target)
                val endsWithTrig = currentText.endsWith(session.trigger)
                val baseText = when {
                    endsWithTrig -> currentText.removeSuffix(session.trigger)
                    currentText.isEmpty() -> ""
                    else -> {
                        LogBuffer.log("Session", "defer id=$shortId reason=text_mismatch curLen=${currentText.length} hint=$showingHint endsWith=false")
                        return@withContext false
                    }
                }
                val ok = ctx.editor.replaceText(target, baseText + output, logCtx = "inl:$shortId")
                if (ok) ctx.editor.recordUndo(baseText, currentSourceId)
                else LogBuffer.log("Session", "defer id=$shortId reason=replace_failed curLen=${currentText.length} outLen=${output.length} hint=$showingHint endsWith=$endsWithTrig")
                ok
            } catch (e: Exception) {
                LogBuffer.log("Session", "defer id=$shortId reason=exc_${e.javaClass.simpleName}")
                false
            } finally {
                ctx.editor.recycleIfUnowned(target)
            }
        }

    suspend fun performCtxInsert(
        sessionId: String,
        moduleId: String,
        output: String,
        clearInput: Boolean,
        markDone: Boolean
    ): Pair<Boolean, String?> = ctx.uiWriteMutex.withLock {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withLock false to "paused"
        val rec = ctx.sessionManager.get(sessionId) ?: return@withLock false to "missing"
        val live = ctx.sessionManager.getLiveState(sessionId)
        if (live != null && live.markedDone.get()) return@withLock false to "done"
        val session = rec.session
        if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, session.originPackage)) return@withLock false to "disallowed"
        live?.calledAction?.set(true)

        val curData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), moduleId)
        val matchRes = ctx.verifyInsertContextMatch(session, curData)
        live?.contextChanged?.set(matchRes.match != ContextMatch.STRONG)
        if (matchRes.match != ContextMatch.STRONG) {
            LogBuffer.log("Session", "ctx_defer id=${session.id.take(8)} reason=match_${matchRes.match.name}:${matchRes.reason}")
            ctx.spawnDeferredNotification(session, output, bodyRes = R.string.session_notif_body_context_changed)
            if (markDone) ctx.markLiveSessionDone(sessionId, live)
            return@withLock true to "deferred"
        }

        val inputDeferReason = withContext(Dispatchers.IO) {
            val target = ctx.nodes.findInsertTarget(session, curData.inputViewId) ?: return@withContext "no_target"
            try {
                if (target.isPassword || !target.isEditable ||
                    !ctx.moduleRuntime.isModulePackageAllowed(moduleId, target.packageName?.toString())
                ) return@withContext "target_disallowed"
                val currentText = ctx.nodes.effectiveInputText(target)
                if (InputSafetyHelper.canAutoWriteInput(currentText, live?.expectedInputText, currentText.isEmpty())) null
                else {
                    val hint = ctx.nodes.nodeHint(target)
                    val cachedHint = if (hint.isNullOrEmpty()) ctx.nodes.cachedNodeHint(target) else null
                    "input_changed curLen=${currentText.length} expLen=${live?.expectedInputText?.length ?: -1} showHint=${ctx.nodes.isShowingHint(target)} hintLen=${hint?.length ?: -1} cacheLen=${cachedHint?.length ?: -1}"
                }
            } finally {
                target.safeRecycle()
            }
        }
        if (inputDeferReason != null) {
            LogBuffer.log("Session", "ctx_defer id=${session.id.take(8)} reason=$inputDeferReason")
            ctx.spawnDeferredNotification(session, output, bodyRes = R.string.session_notif_body_input_changed)
            if (markDone) ctx.markLiveSessionDone(sessionId, live)
            return@withLock true to "deferred"
        }

        if (!session.replyMetaJson.isNullOrBlank()) {
            val budgetMs = minOf(ctx.getModuleReplyLookupMaxMs(moduleId), SessionContextOps.MAX_REPLY_SCROLL_BUDGET_MS)
            val overlayAnchor = PromptAnchorResolver.resolve(ctx.service, ctx.screenBridge, null, session.originPackage)
            withContext(Dispatchers.Main) { ctx.contextOverlay.show(ctx.service.getString(R.string.overlay_finding_context), overlayAnchor) }
            val tag = try {
                ctx.appAdapterHost.beforeInsert(session, budgetMs)
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { ctx.contextOverlay.dismiss() }
            }
            if (tag == "context_lost") {
                LogBuffer.log("Session", "ctx_defer id=${session.id.take(8)} reason=context_lost")
                ctx.spawnDeferredNotification(session, output, bodyRes = R.string.session_notif_body_context_changed)
                if (markDone) ctx.markLiveSessionDone(sessionId, live)
                return@withLock true to "deferred"
            }
        }

        val wrote = withContext(Dispatchers.IO) {
            if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withContext false
            val target = ctx.nodes.findInsertTarget(session, curData.inputViewId) ?: return@withContext false
            try {
                if (target.isPassword || !target.isEditable ||
                    !ctx.moduleRuntime.isModulePackageAllowed(moduleId, target.packageName?.toString())
                ) return@withContext false
                val currentText = ctx.nodes.effectiveInputText(target)
                val useSpan = live != null && live.autoCleared && !live.consumedSpan.get() && currentText == live.expectedInputText
                val triggerToStrip = if (live != null && live.autoCleared) "" else session.trigger
                val newText = when {
                    clearInput -> output
                    useSpan -> InputSafetyHelper.insertAtSpan(live.originBefore, live.originAfter, output)
                    else -> SessionTextHelper.resolveDeferredInsertText(currentText, triggerToStrip, output)
                }
                val ok = ctx.editor.replaceText(target, newText, moduleId = moduleId, logCtx = "ci:${session.id.take(8)}")
                if (ok) {
                    ctx.editor.recordUndo(currentText, ctx.nodes.sourceId(target))
                    live?.consumedSpan?.set(true)
                    live?.expectedInputText = newText
                }
                ok
            } finally {
                ctx.editor.recycleIfUnowned(target)
            }
        }
        if (wrote) {
            ctx.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            ctx.statsManager.recordUsage(session.commandName)
            if (markDone) ctx.markLiveSessionDone(sessionId, live)
            true to null
        } else {
            LogBuffer.log("Session", "ctx_defer id=${session.id.take(8)} reason=write_failed")
            ctx.spawnDeferredNotification(session, output, bodyRes = R.string.session_notif_body_write_failed)
            if (markDone) ctx.markLiveSessionDone(sessionId, live)
            true to "deferred"
        }
    }

    private suspend fun insertNonDestructively(
        session: BotSession,
        output: String,
        fallbackInputViewId: String?,
        triggerToStrip: String
    ): InsertOutcome {
        val shortId = session.id.take(8)
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return InsertOutcome.MISMATCH
        val latestData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), session.moduleId)
        val latestContext = latestData.context
        if (session.fingerprint.hasStructure &&
            !ChatFingerprintMatcher.hasSameIdentity(session.fingerprint, latestContext.fingerprint)
        ) {
            LogBuffer.log("Session", "insert_abort id=$shortId reason=identity_lost")
            return InsertOutcome.MISMATCH
        }
        val inputViewId = latestData.inputViewId ?: fallbackInputViewId
        return withContext(Dispatchers.IO) {
            if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withContext InsertOutcome.MISMATCH
            val target = ctx.nodes.findInsertTarget(session, inputViewId) ?: run {
                LogBuffer.log("Session", "insert_abort id=$shortId reason=no_target")
                return@withContext InsertOutcome.WRITE_FAILED
            }
            try {
                if (target.isPassword || !target.isEditable ||
                    !ctx.moduleRuntime.isModulePackageAllowed(session.moduleId, target.packageName?.toString())
                ) {
                    LogBuffer.log("Session", "insert_abort id=$shortId reason=target_disallowed")
                    return@withContext InsertOutcome.MISMATCH
                }
                val currentWindowId = try { target.windowId } catch (_: Exception) { -1 }
                val currentSourceId = ctx.nodes.sourceId(target)
                if (!session.fingerprint.hasStructure) {
                    val res = ChatFingerprintMatcher.compareDetailed(
                        origin = session.fingerprint,
                        current = latestContext.fingerprint,
                        originWindowId = session.originWindowId,
                        currentWindowId = currentWindowId,
                        originSourceId = session.originSourceId,
                        currentSourceId = currentSourceId
                    )
                    if (res.match != ContextMatch.STRONG) {
                        LogBuffer.log("Session", "insert_abort id=$shortId reason=${res.reason}")
                        return@withContext InsertOutcome.MISMATCH
                    }
                }
                val showingHint = ctx.nodes.isShowingHint(target)
                val hint = ctx.nodes.nodeHint(target)
                val cachedHint = if (hint.isNullOrEmpty()) ctx.nodes.cachedNodeHint(target) else null
                val currentText = ctx.nodes.effectiveInputText(target)
                val newText = SessionTextHelper.resolveDeferredInsertText(currentText, triggerToStrip, output)
                val ok = ctx.editor.replaceText(target, newText, moduleId = session.moduleId, logCtx = "ins:$shortId")
                LogBuffer.log("Session", "insert_write id=$shortId ok=$ok focused=${target.isFocused} hint=$showingHint hintLen=${hint?.length ?: -1} cacheLen=${cachedHint?.length ?: -1} curLen=${currentText.length} outLen=${output.length} newNl=${newText.contains('\n')}")
                if (ok) {
                    ctx.editor.recordUndo(currentText, currentSourceId)
                    InsertOutcome.INSERTED
                } else InsertOutcome.WRITE_FAILED
            } catch (e: Exception) {
                LogBuffer.log("Session", "insert_abort id=$shortId reason=exc_${e.javaClass.simpleName}")
                InsertOutcome.WRITE_FAILED
            } finally {
                ctx.editor.recycleIfUnowned(target)
            }
        }
    }
}
