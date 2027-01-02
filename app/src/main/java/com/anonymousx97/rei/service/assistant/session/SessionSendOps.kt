package com.anonymousx97.rei.service.assistant.session

import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityNodeInfo
import com.anonymousx97.rei.R
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.service.assistant.PromptAnchorResolver
import com.anonymousx97.rei.service.assistant.safeRecycle
import com.anonymousx97.rei.session.BotSession
import com.anonymousx97.rei.session.ContextMatch
import com.anonymousx97.rei.session.InputSafetyHelper
import com.anonymousx97.rei.session.SessionLiveState
import com.anonymousx97.rei.session.SessionNotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Per-action confirmed Send pipeline (`confirm_send` -> strict empty-draft check ->
 * reply re-attach -> adapter `click_send` -> Kotlin-authorized `performCtxCommitSend`).
 */
internal class SessionSendOps(
    private val ctx: SessionContextOps,
    private val insertOps: SessionInsertOps
) {
    /** Active Kotlin-authorized send target; ctxCommitSend fails closed outside writeAndClickSend. */
    @Volatile
    private var activeSendTarget: Triple<BotSession, SessionLiveState?, String?>? = null

    fun handleSessionSend(sessionId: String): Boolean {
        if (ctx.isDestroyed()) return false
        if (ctx.securityGuard.isPaused()) {
            ctx.serviceScope.launch { ctx.showToast(ctx.service.getString(R.string.toast_session_paused)) }
            return true
        }
        ctx.app.sweepAndNotifyExpired()
        val ready = ctx.sessionManager.getReadyResult(sessionId) ?: return false
        val session = ready.first
        if (!session.allowSendAction) {
            ctx.serviceScope.launch {
                ctx.showToast(ctx.service.getString(R.string.toast_send_kept_reason, "not_send_session"))
            }
            return true
        }
        if (!ctx.moduleRuntime.isModulePackageAllowed(session.moduleId, session.originPackage)) {
            ctx.serviceScope.launch { ctx.showToast(ctx.service.getString(R.string.toast_app_not_allowed)) }
            return true
        }
        val jobKey = "send:$sessionId"
        if (ctx.activeSessionJobs.containsKey(jobKey)) return true
        val job = ctx.serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                ctx.uiWriteMutex.withLock {
                    if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) {
                        ctx.showToast(ctx.service.getString(R.string.toast_session_paused))
                        return@withLock
                    }
                    ctx.app.sweepAndNotifyExpired()
                    val liveReady = ctx.sessionManager.getReadyResult(sessionId) ?: return@withLock
                    val liveSession = liveReady.first
                    val liveText = liveReady.second
                    if (!liveSession.allowSendAction) {
                        ctx.showToast(ctx.service.getString(R.string.toast_send_kept_reason, "not_send_session"))
                        return@withLock
                    }
                    if (!ctx.moduleRuntime.isModulePackageAllowed(liveSession.moduleId, liveSession.originPackage)) {
                        ctx.showToast(ctx.service.getString(R.string.toast_app_not_allowed))
                        return@withLock
                    }
                    ctx.dismissNotificationShadeAndWait()
                    if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withLock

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
                    if (initialResult.match != ContextMatch.STRONG) {
                        LogBuffer.log("Session", "send_btn_fail id=${liveSession.id.take(8)} reason=context_mismatch:${initialResult.reason}")
                        ctx.showToast(ctx.service.getString(R.string.toast_session_context_mismatch))
                        return@withLock
                    }
                    val preCheck = withContext(Dispatchers.IO) {
                        val target = ctx.nodes.findInsertTarget(liveSession, initialData.inputViewId)
                            ?: return@withContext "no_target"
                        try {
                            when {
                                target.isPassword -> "password_field"
                                !target.isEditable -> "not_editable"
                                !ctx.moduleRuntime.isModulePackageAllowed(liveSession.moduleId, target.packageName?.toString()) -> "disallowed"
                                ctx.nodes.effectiveInputText(target).isNotEmpty() -> "draft_remaining"
                                else -> null
                            }
                        } finally {
                            target.safeRecycle()
                        }
                    }
                    if (preCheck != null) {
                        LogBuffer.log("Session", "send_btn_fail id=${liveSession.id.take(8)} reason=$preCheck")
                        ctx.showToast(ctx.service.getString(R.string.toast_send_kept_reason, preCheck))
                        return@withLock
                    }
                    if (!liveSession.replyMetaJson.isNullOrBlank()) {
                        val budgetMs = minOf(ctx.getModuleReplyLookupMaxMs(liveSession.moduleId), SessionContextOps.MAX_REPLY_SCROLL_BUDGET_MS)
                        val anchor = PromptAnchorResolver.resolve(ctx.service, ctx.screenBridge, null, liveSession.originPackage)
                        withContext(Dispatchers.Main) { ctx.contextOverlay.show(ctx.service.getString(R.string.overlay_finding_context), anchor) }
                        val tag = try {
                            ctx.appAdapterHost.beforeInsert(liveSession, budgetMs)
                        } finally {
                            withContext(NonCancellable + Dispatchers.Main) { ctx.contextOverlay.dismiss() }
                        }
                        if (tag != "attached" && tag != "already_attached") {
                            LogBuffer.log("Session", "send_btn_fail id=${liveSession.id.take(8)} reason=reply_attach_failed:$tag")
                            ctx.showToast(ctx.service.getString(R.string.toast_send_kept_reason, "reply_attach_failed"))
                            return@withLock
                        }
                    }
                    val (ok, reason) = writeAndClickSend(liveSession, liveSession.moduleId, null, initialData.inputViewId, liveText)
                    if (ok) {
                        ctx.sessionManager.discard(liveSession.id)
                        SessionNotificationHelper.cancel(ctx.service.applicationContext, liveSession.notificationId)
                    } else {
                        ctx.showToast(ctx.service.getString(R.string.toast_send_kept_reason, reason ?: "failed"))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogBuffer.log("Session", "send_btn_fail id=${sessionId.take(8)} reason=exc_${e.javaClass.simpleName}")
                if (!ctx.isDestroyed() && !ctx.securityGuard.isPaused()) {
                    ctx.showToast(ctx.service.getString(R.string.toast_send_kept_reason, e.javaClass.simpleName))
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

    suspend fun performCtxSend(
        sessionId: String,
        moduleId: String,
        output: String,
        clearInput: Boolean,
        markDone: Boolean,
        replyOverrideJson: String? = null,
        confirm: Boolean = true
    ): Pair<Boolean, String?> {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) {
            LogBuffer.log("Session", "send_fail id=${sessionId.take(8)} reason=paused")
            ctx.showToast(ctx.service.getString(R.string.toast_session_paused))
            return false to "paused"
        }
        val preRec = ctx.sessionManager.get(sessionId) ?: run {
            LogBuffer.log("Session", "send_fail id=${sessionId.take(8)} reason=missing")
            ctx.showToast(ctx.service.getString(R.string.toast_send_not_saved_reason, "missing"))
            return false to "missing"
        }
        val preLive = ctx.sessionManager.getLiveState(sessionId)
        if (preLive != null && preLive.markedDone.get()) {
            LogBuffer.log("Session", "send_fail id=${sessionId.take(8)} reason=done")
            ctx.showToast(ctx.service.getString(R.string.toast_send_not_saved_reason, "done"))
            return false to "done"
        }
        val preSession = preRec.session
        val preEffective = if (!replyOverrideJson.isNullOrBlank()) {
            preSession.copy(replyKey = replyOverrideJson, replyMetaJson = replyOverrideJson)
        } else preSession
        if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, preSession.originPackage)) {
            LogBuffer.log("Session", "send_fail id=${preSession.id.take(8)} reason=disallowed")
            ctx.showToast(ctx.service.getString(R.string.toast_app_not_allowed))
            return false to "disallowed"
        }

        // Prompt BEFORE acquiring uiWriteMutex so ignoring it never deadlocks other commands.
        val finalOutput = if (confirm) {
            val promptAnchor = withContext(Dispatchers.IO) {
                val target = ctx.nodes.findInsertTarget(preSession, null)
                try {
                    PromptAnchorResolver.resolve(ctx.service, ctx.screenBridge, target, preSession.originPackage)
                } finally {
                    target?.safeRecycle()
                }
            }
            val (confirmChoice, edited) = try {
                ctx.promptOverlay.setNextPromptAnchor(promptAnchor, moduleId)
                ctx.appAdapterHost.confirmSend(preEffective, output)
            } finally {
                ctx.promptOverlay.setNextPromptAnchor(null, moduleId)
            }
            // Allow window focus to return from the overlay/IME to the target app.
            if (confirmChoice == "allow" || confirmChoice == "insert") {
                repeat(10) {
                    if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@repeat
                    if (ctx.nodes.readActiveWindowPackage() == preSession.originPackage) return@repeat
                    delay(80L)
                }
            }
            when (confirmChoice) {
                "insert" -> return insertOps.performCtxInsert(sessionId, moduleId, edited, clearInput, markDone)
                "allow" -> edited
                else -> {
                    LogBuffer.log("Session", "send_fail id=${preSession.id.take(8)} reason=send_rejected")
                    ctx.deferSendNotification(preEffective, edited, "send_rejected")
                    ctx.showToast(ctx.service.getString(R.string.toast_send_rejected_saved))
                    if (markDone) ctx.markLiveSessionDone(sessionId, preLive)
                    return false to "send_rejected"
                }
            }
        } else {
            output
        }

        return ctx.uiWriteMutex.withLock {
            if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) {
                LogBuffer.log("Session", "send_fail id=${sessionId.take(8)} reason=paused")
                ctx.showToast(ctx.service.getString(R.string.toast_session_paused))
                return@withLock false to "paused"
            }
            val rec = ctx.sessionManager.get(sessionId) ?: run {
                LogBuffer.log("Session", "send_fail id=${sessionId.take(8)} reason=missing")
                ctx.showToast(ctx.service.getString(R.string.toast_send_not_saved_reason, "missing"))
                return@withLock false to "missing"
            }
            val live = ctx.sessionManager.getLiveState(sessionId)
            if (live != null && live.markedDone.get()) {
                LogBuffer.log("Session", "send_fail id=${sessionId.take(8)} reason=done")
                ctx.showToast(ctx.service.getString(R.string.toast_send_not_saved_reason, "done"))
                return@withLock false to "done"
            }
            val session = rec.session
            val effectiveSession = if (!replyOverrideJson.isNullOrBlank()) {
                session.copy(replyKey = replyOverrideJson, replyMetaJson = replyOverrideJson)
            } else session
            if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, session.originPackage)) {
                LogBuffer.log("Session", "send_fail id=${session.id.take(8)} reason=disallowed")
                ctx.showToast(ctx.service.getString(R.string.toast_app_not_allowed))
                return@withLock false to "disallowed"
            }
            live?.calledAction?.set(true)

            val curData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), moduleId)
            val matchRes = ctx.verifyInsertContextMatch(session, curData)
            live?.contextChanged?.set(matchRes.match != ContextMatch.STRONG)
            if (matchRes.match != ContextMatch.STRONG) {
                LogBuffer.log("Session", "send_fail id=${session.id.take(8)} reason=context_mismatch:${matchRes.reason}")
                ctx.deferSendNotification(effectiveSession, finalOutput, "context_mismatch")
                ctx.showToast(ctx.service.getString(R.string.toast_send_failed_reason, "context_mismatch"))
                if (markDone) ctx.markLiveSessionDone(sessionId, live)
                return@withLock false to "context_mismatch"
            }
            val preWriteCheck = withContext(Dispatchers.IO) {
                val target = ctx.nodes.findInsertTarget(session, curData.inputViewId) ?: return@withContext "no_target"
                try {
                    val currentText = ctx.nodes.effectiveInputText(target)
                    when {
                        target.isPassword -> "password_field"
                        !target.isEditable -> "not_editable"
                        !ctx.moduleRuntime.isModulePackageAllowed(moduleId, target.packageName?.toString()) -> "disallowed"
                        !InputSafetyHelper.canAutoWriteInput(currentText, live?.expectedInputText, currentText.isEmpty()) -> "input_changed"
                        currentText.isNotEmpty() -> "draft_remaining"
                        else -> null
                    }
                } finally {
                    target.safeRecycle()
                }
            }
            if (preWriteCheck != null) {
                LogBuffer.log("Session", "send_fail id=${session.id.take(8)} reason=$preWriteCheck")
                ctx.deferSendNotification(effectiveSession, finalOutput, preWriteCheck)
                ctx.showToast(ctx.service.getString(R.string.toast_send_failed_reason, preWriteCheck))
                if (markDone) ctx.markLiveSessionDone(sessionId, live)
                return@withLock false to preWriteCheck
            }
            if (!effectiveSession.replyMetaJson.isNullOrBlank()) {
                val budgetMs = minOf(ctx.getModuleReplyLookupMaxMs(moduleId), SessionContextOps.MAX_REPLY_SCROLL_BUDGET_MS)
                val anchor = PromptAnchorResolver.resolve(ctx.service, ctx.screenBridge, null, effectiveSession.originPackage)
                withContext(Dispatchers.Main) { ctx.contextOverlay.show(ctx.service.getString(R.string.overlay_finding_context), anchor) }
                val tag = try {
                    ctx.appAdapterHost.beforeInsert(effectiveSession, budgetMs)
                } finally {
                    withContext(NonCancellable + Dispatchers.Main) { ctx.contextOverlay.dismiss() }
                }
                if (tag != "attached" && tag != "already_attached") {
                    LogBuffer.log("Session", "send_fail id=${effectiveSession.id.take(8)} reason=reply_attach_failed:$tag")
                    ctx.deferSendNotification(effectiveSession, finalOutput, "reply_attach_failed")
                    ctx.showToast(ctx.service.getString(R.string.toast_send_failed_reason, "reply_attach_failed"))
                    if (markDone) ctx.markLiveSessionDone(sessionId, live)
                    return@withLock false to "reply_attach_failed"
                }
            }
            val (ok, reason) = writeAndClickSend(effectiveSession, moduleId, live, curData.inputViewId, finalOutput)
            if (ok) {
                if (markDone) ctx.markLiveSessionDone(sessionId, live)
                true to null
            } else {
                val failReason = reason ?: "send_click_failed"
                if (failReason == "paused" || failReason == "worker_died" || failReason == "service_disconnected") {
                    if (markDone) ctx.markLiveSessionDone(sessionId, live)
                    ctx.showToast(ctx.service.getString(R.string.toast_session_paused))
                    false to "paused"
                } else {
                    ctx.deferSendNotification(effectiveSession, finalOutput, failReason)
                    if (markDone) ctx.markLiveSessionDone(sessionId, live)
                    ctx.showToast(ctx.service.getString(R.string.toast_send_failed_reason, failReason))
                    false to failReason
                }
            }
        }
    }

    suspend fun performCtxCommitSend(
        ownerId: String,
        moduleId: String,
        sessionId: String,
        sendRef: Int,
        expectedText: String
    ): Pair<Boolean, String?> {
        val active = activeSendTarget ?: return false to "no_active_send"
        val (session, live, initialInputViewId) = active
        if (session.id != sessionId) return false to "session_mismatch"
        val effModuleId = session.moduleId
        if (moduleId.isNotEmpty() && moduleId != effModuleId) return false to "disallowed"
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return false to "paused"
        if (!ctx.moduleRuntime.isModulePackageAllowed(effModuleId, session.originPackage)) return false to "disallowed"

        val postData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), effModuleId)
        val postMatch = ctx.verifyInsertContextMatch(session, postData)
        if (postMatch.match != ContextMatch.STRONG) {
            live?.contextChanged?.set(true)
            return false to "context_mismatch"
        }
        val clickErr = withContext(Dispatchers.IO) {
            if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withContext "paused"
            if (!ctx.moduleRuntime.isModulePackageAllowed(effModuleId, session.originPackage)) return@withContext "disallowed"
            val target = ctx.nodes.findInsertTarget(session, postData.inputViewId ?: initialInputViewId)
                ?: return@withContext "input_changed"
            try {
                if (target.isPassword || !target.isEditable ||
                    !ctx.moduleRuntime.isModulePackageAllowed(effModuleId, target.packageName?.toString())
                ) return@withContext "disallowed"
                if (ctx.nodes.effectiveInputText(target) != expectedText) return@withContext "input_changed"
                val clicked = ctx.screenBridge.nodeAction(sendRef, AccessibilityNodeInfo.ACTION_CLICK, null, ownerId)
                if (clicked) {
                    ctx.editor.cancelPendingTextVerification()
                    null
                } else "send_click_failed"
            } finally {
                ctx.editor.recycleIfUnowned(target)
            }
        }
        if (clickErr != null) return false to clickErr
        live?.expectedInputText = ""
        LogBuffer.log("Session", "send_ok id=${session.id.take(8)}")
        ctx.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        ctx.statsManager.recordUsage(session.commandName)
        return true to null
    }

    private suspend fun writeAndClickSend(
        session: BotSession,
        moduleId: String,
        live: SessionLiveState?,
        initialInputViewId: String?,
        output: String
    ): Pair<Boolean, String?> {
        if (!ctx.securityGuard.isAllowed(session.originPackage)) {
            LogBuffer.log("Session", "send_fail id=${session.id.take(8)} reason=not_in_global_allowlist")
            return false to "not_in_global_allowlist"
        }
        val preSendState = ctx.appAdapterHost.beforeSend(session.originPackage)
        val wroteErrorOrNew: Pair<String?, String?> = withContext(Dispatchers.IO) {
            if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withContext null to "paused"
            val target = ctx.nodes.findInsertTarget(session, initialInputViewId) ?: return@withContext null to "no_target"
            try {
                if (target.isPassword) return@withContext null to "password_field"
                if (!target.isEditable) return@withContext null to "not_editable"
                if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, target.packageName?.toString())) return@withContext null to "disallowed"
                val currentText = ctx.nodes.effectiveInputText(target)
                if (currentText.isNotEmpty()) return@withContext null to "draft_remaining"
                val ok = ctx.editor.replaceText(target, output, moduleId = moduleId, logCtx = "cs:${session.id.take(8)}")
                if (ok) {
                    ctx.editor.recordUndo(currentText, ctx.nodes.sourceId(target))
                    live?.consumedSpan?.set(true)
                    live?.expectedInputText = output
                    output to null
                } else null to "write_failed"
            } finally {
                ctx.editor.recycleIfUnowned(target)
            }
        }
        val wroteNewText = wroteErrorOrNew.first
        if (wroteNewText == null) {
            val err = wroteErrorOrNew.second ?: "write_failed"
            LogBuffer.log("Session", "send_fail id=${session.id.take(8)} reason=$err")
            return false to err
        }
        val (ok, reason) = try {
            activeSendTarget = Triple(session, live, initialInputViewId)
            ctx.appAdapterHost.clickSend(session, wroteNewText, preSendState)
        } finally {
            activeSendTarget = null
        }
        if (ok) return true to null
        val failReason = reason ?: "send_click_failed"
        LogBuffer.log("Session", "send_fail id=${session.id.take(8)} reason=$failReason allowlist=${ctx.securityGuard.isAllowed(session.originPackage)} activePkg=${ctx.nodes.readActiveWindowPackage().orEmpty()}")
        return false to failReason
    }
}
