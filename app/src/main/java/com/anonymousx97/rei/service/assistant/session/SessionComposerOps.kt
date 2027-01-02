package com.anonymousx97.rei.service.assistant.session

import android.view.HapticFeedbackConstants
import com.anonymousx97.rei.service.assistant.setClipboardText
import com.anonymousx97.rei.R
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.manager.RamPolicy
import com.anonymousx97.rei.session.BotSession
import com.anonymousx97.rei.session.ContextMatch
import com.anonymousx97.rei.session.ForegroundPlan
import com.anonymousx97.rei.session.SessionForegroundPlanner
import com.anonymousx97.rei.session.SessionLiveState
import com.anonymousx97.rei.session.SessionNotificationHelper
import com.anonymousx97.rei.session.SessionStatus
import com.anonymousx97.rei.session.SessionTextHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Bound session composer actions (`notify`, `clear_input`, `set_text`, `paste`, `undo`, `fg`)
 * and `sdk.clipboard.set()`.
 */
internal class SessionComposerOps(
    private val ctx: SessionContextOps,
    private val insertOps: SessionInsertOps
) {
    suspend fun performCtxNotify(
        sessionId: String,
        moduleId: String,
        output: String,
        clearInput: Boolean,
        markDone: Boolean,
        editId: String?
    ): Pair<String?, String?> = if (clearInput) {
        ctx.uiWriteMutex.withLock {
            performCtxNotifyInternal(sessionId, moduleId, output, true, markDone, editId)
        }
    } else {
        performCtxNotifyInternal(sessionId, moduleId, output, false, markDone, editId)
    }

    private suspend fun performCtxNotifyInternal(
        sessionId: String,
        moduleId: String,
        output: String,
        clearInput: Boolean,
        markDone: Boolean,
        editId: String?
    ): Pair<String?, String?> {
        val rec = ctx.sessionManager.get(sessionId) ?: return null to "missing"
        val live = ctx.sessionManager.getLiveState(sessionId)
        if (live != null && live.markedDone.get()) return null to "done"
        live?.calledAction?.set(true)
        if (clearInput && !ctx.isDestroyed() && !ctx.securityGuard.isPaused()) {
            performCtxClearInputLocked(rec.session, moduleId, live)
        }
        val result: Pair<String?, String?> = if (!editId.isNullOrBlank()) {
            val existing = ctx.sessionManager.get(editId)
            if (existing == null ||
                existing.status != SessionStatus.READY ||
                existing.session.moduleId != moduleId ||
                existing.session.originPackage != rec.session.originPackage
            ) {
                null to "missing"
            } else {
                val payloadBytes = RamPolicy.estimateStringBytes(output)
                val expiresAtMs = if (ctx.app.ramPolicy.isLargePayload(payloadBytes)) {
                    System.currentTimeMillis() + RamPolicy.LARGE_DATA_TTL_MS
                } else null
                val updated = ctx.sessionManager.updateReadyResult(editId, output, expiresAtMs, payloadBytes)
                if (updated == null) {
                    null to "missing"
                } else {
                    if (ctx.securityGuard.isDeferredNotificationsEnabled()) {
                        SessionNotificationHelper.showDeferred(
                            ctx.service.applicationContext,
                            updated.session,
                            bodyRes = R.string.session_notif_body_context_changed
                        )
                    }
                    ctx.app.enforceRamQuotasAfterSessionReady(updated)
                    ctx.scheduleNextExpirySweep()
                    if (ctx.sessionManager.get(editId) != null) editId to null else null to "quota_evicted"
                }
            }
        } else {
            val createdId = ctx.spawnDeferredNotification(
                rec.session,
                output,
                bodyRes = R.string.session_notif_body_context_changed
            )
            if (createdId != null) createdId to null else null to "quota_evicted"
        }
        if (markDone) ctx.markLiveSessionDone(sessionId, live)
        return result
    }

    suspend fun performCtxClearInput(sessionId: String, moduleId: String): Pair<Boolean, String?> =
        ctx.uiWriteMutex.withLock {
            val rec = ctx.sessionManager.get(sessionId) ?: return@withLock false to "missing"
            val live = ctx.sessionManager.getLiveState(sessionId)
            val ok = performCtxClearInputLocked(rec.session, moduleId, live)
            if (!ok) LogBuffer.log("Ctx", "clear_input failed mod=$moduleId")
            ok to if (ok) null else "clear_failed"
        }

    private suspend fun performCtxClearInputLocked(
        session: BotSession,
        moduleId: String,
        live: SessionLiveState?
    ): Boolean {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return false
        if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, session.originPackage)) return false
        val curData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), moduleId)
        if (ctx.verifyInsertContextMatch(session, curData).match != ContextMatch.STRONG) return false
        return withContext(Dispatchers.IO) {
            val target = ctx.nodes.findInsertTarget(session, curData.inputViewId) ?: return@withContext false
            try {
                if (target.isPassword || !target.isEditable ||
                    !ctx.moduleRuntime.isModulePackageAllowed(moduleId, target.packageName?.toString())
                ) return@withContext false
                val ok = ctx.editor.replaceText(target, "", moduleId = moduleId, logCtx = "wipe:${session.id.take(8)}")
                if (ok) live?.expectedInputText = ""
                ok
            } finally {
                ctx.editor.recycleIfUnowned(target)
            }
        }
    }

    suspend fun performCtxSetText(
        sessionId: String,
        moduleId: String,
        newText: String,
        undoText: String?
    ): Pair<Boolean, String?> = ctx.uiWriteMutex.withLock {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withLock false to "paused"
        val rec = ctx.sessionManager.get(sessionId) ?: return@withLock false to "missing"
        val live = ctx.sessionManager.getLiveState(sessionId)
        if (live != null && live.markedDone.get()) return@withLock false to "done"
        val session = rec.session
        if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, session.originPackage)) return@withLock false to "disallowed"
        live?.calledAction?.set(true)
        val curData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), moduleId)
        val (ok, err) = withContext(Dispatchers.IO) {
            if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withContext false to "paused"
            val target = ctx.nodes.findInsertTarget(session, curData.inputViewId) ?: return@withContext false to "no_target"
            try {
                if (target.isPassword || !target.isEditable ||
                    !ctx.moduleRuntime.isModulePackageAllowed(moduleId, target.packageName?.toString())
                ) return@withContext false to "disallowed"
                val prevText = ctx.nodes.effectiveInputText(target)
                val wrote = ctx.editor.replaceText(target, newText, moduleId = moduleId, logCtx = "st:${sessionId.take(8)}")
                if (wrote) {
                    ctx.editor.recordUndo(undoText ?: prevText, ctx.nodes.sourceId(target))
                    live?.expectedInputText = newText
                    live?.consumedSpan?.set(true)
                    true to null
                } else false to "write_failed"
            } finally {
                ctx.editor.recycleIfUnowned(target)
            }
        }
        if (ok) ctx.statsManager.recordUsage(session.commandName)
        else LogBuffer.log("Ctx", "set_text failed mod=$moduleId reason=$err")
        ok to err
    }

    suspend fun performCtxPaste(
        sessionId: String,
        moduleId: String,
        keepPrefix: String,
        undoText: String?
    ): Pair<Boolean, String?> = ctx.uiWriteMutex.withLock {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withLock false to "paused"
        val rec = ctx.sessionManager.get(sessionId) ?: return@withLock false to "missing"
        val live = ctx.sessionManager.getLiveState(sessionId)
        if (live != null && live.markedDone.get()) return@withLock false to "done"
        val session = rec.session
        if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, session.originPackage)) return@withLock false to "disallowed"
        live?.calledAction?.set(true)
        val curData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), moduleId)
        val target = withContext(Dispatchers.IO) {
            ctx.nodes.findInsertTarget(session, curData.inputViewId)
        } ?: return@withLock false to "no_target"
        try {
            val pasted = ctx.editor.pasteFromSystemClipboard(target, keepPrefix, moduleId = moduleId)
            if (pasted != null) {
                ctx.editor.recordUndo(undoText ?: keepPrefix, ctx.nodes.sourceId(target))
                live?.expectedInputText = pasted
                live?.consumedSpan?.set(true)
                ctx.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                ctx.statsManager.recordUsage(session.commandName)
                return@withLock true to null
            }
            val fallback = ctx.editor.lastCopiedText
            if (fallback.isNullOrEmpty()) {
                LogBuffer.log("Ctx", "paste failed mod=$moduleId reason=empty")
                ctx.performHapticFeedback(HapticFeedbackConstants.REJECT)
                return@withLock false to "empty"
            }
            val combined = keepPrefix + fallback
            val wrote = ctx.editor.replaceText(target, combined, moduleId = moduleId, logCtx = "pst:${sessionId.take(8)}")
            if (wrote) {
                ctx.editor.recordUndo(undoText ?: keepPrefix, ctx.nodes.sourceId(target))
                live?.expectedInputText = combined
                live?.consumedSpan?.set(true)
                ctx.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                ctx.statsManager.recordUsage(session.commandName)
                true to null
            } else {
                ctx.performHapticFeedback(HapticFeedbackConstants.REJECT)
                false to "write_failed"
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { ctx.editor.recycleIfUnowned(target) }
        }
    }

    suspend fun performCtxUndo(
        sessionId: String,
        moduleId: String,
        currentText: String
    ): Pair<Boolean, String?> = ctx.uiWriteMutex.withLock {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withLock false to "paused"
        val rec = ctx.sessionManager.get(sessionId) ?: return@withLock false to "missing"
        val live = ctx.sessionManager.getLiveState(sessionId)
        if (live != null && live.markedDone.get()) return@withLock false to "done"
        val session = rec.session
        if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, session.originPackage)) return@withLock false to "disallowed"
        live?.calledAction?.set(true)
        val curData = ctx.captureAdapterData(ctx.nodes.readActiveWindowPackage(), moduleId)
        val target = withContext(Dispatchers.IO) {
            ctx.nodes.findInsertTarget(session, curData.inputViewId)
        } ?: return@withLock false to "no_target"
        try {
            val previousText = ctx.editor.lastOriginalText
            val undoId = ctx.editor.lastUndoSourceId
            if (previousText == null || undoId != ctx.nodes.sourceId(target)) {
                LogBuffer.log("Ctx", "undo failed mod=$moduleId reason=empty")
                ctx.performHapticFeedback(HapticFeedbackConstants.REJECT)
                return@withLock false to "empty"
            }
            val wrote = ctx.editor.replaceText(target, previousText, moduleId = moduleId, logCtx = "und:${sessionId.take(8)}")
            if (wrote) {
                ctx.editor.lastOriginalText = currentText.trim()
                live?.expectedInputText = previousText
                live?.consumedSpan?.set(true)
                ctx.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                ctx.statsManager.recordUsage(session.commandName)
                true to null
            } else {
                ctx.performHapticFeedback(HapticFeedbackConstants.REJECT)
                false to "write_failed"
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { ctx.editor.recycleIfUnowned(target) }
        }
    }

    suspend fun performCtxFg(
        sessionId: String,
        moduleId: String,
        precedingText: String
    ): Pair<Boolean, String?> = ctx.uiWriteMutex.withLock {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withLock false to "paused"
        val rec = ctx.sessionManager.get(sessionId) ?: return@withLock false to "missing"
        val live = ctx.sessionManager.getLiveState(sessionId)
        if (live != null && live.markedDone.get()) return@withLock false to "done"
        val session = rec.session
        if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, session.originPackage)) return@withLock false to "disallowed"
        live?.calledAction?.set(true)
        ctx.app.sweepAndNotifyExpired()
        val curData = ctx.captureAdapterData(session.originPackage, moduleId)
        val target = withContext(Dispatchers.IO) {
            ctx.nodes.findInsertTarget(session, curData.inputViewId)
        } ?: return@withLock false to "no_target"
        try {
            val curWindowId = try { target.windowId } catch (_: Exception) { -1 }
            val curSourceId = ctx.nodes.sourceId(target)
            val planned = SessionForegroundPlanner.plan(
                records = ctx.sessionManager.listRecords(),
                currentFingerprint = curData.context.fingerprint,
                currentWindowId = curWindowId,
                currentSourceId = curSourceId,
                isModuleAllowed = { modId, pkg -> ctx.moduleRuntime.isModulePackageAllowed(modId, pkg) }
            )
            when (val plan = planned.plan) {
                is ForegroundPlan.None -> {
                    withContext(Dispatchers.IO) { ctx.editor.replaceText(target, precedingText, moduleId = moduleId) }
                    val msg = when {
                        planned.skippedAmbiguous > 0 -> ctx.service.getString(R.string.toast_fg_skipped_ambiguous, planned.skippedAmbiguous)
                        planned.runningMatching > 0 -> ctx.service.getString(R.string.toast_fg_running, planned.runningMatching)
                        planned.skippedDisallowed > 0 -> ctx.service.getString(R.string.toast_app_not_allowed)
                        else -> ctx.service.getString(R.string.toast_fg_none)
                    }
                    ctx.showToast(msg)
                    ctx.statsManager.recordUsage(session.commandName)
                    false to msg
                }
                is ForegroundPlan.Single -> {
                    val outcome = insertOps.executeSingleInsertFlow(plan.record.session, plan.record.resultText.orEmpty(), curData.inputViewId, session.trigger, null)
                    if (outcome == InsertOutcome.INSERTED) {
                        ctx.statsManager.recordUsage(session.commandName)
                        true to null
                    } else false to outcome.name.lowercase()
                }
                is ForegroundPlan.PopOldest -> {
                    val outcome = insertOps.executeSingleInsertFlow(plan.record.session, plan.record.resultText.orEmpty(), curData.inputViewId, session.trigger, plan.totalCount)
                    if (outcome == InsertOutcome.INSERTED) {
                        ctx.statsManager.recordUsage(session.commandName)
                        true to null
                    } else false to outcome.name.lowercase()
                }
                is ForegroundPlan.Merge -> {
                    val firstSession = plan.records.first().session
                    val ok = withContext(Dispatchers.IO) {
                        if (ctx.isDestroyed() || !ctx.moduleRuntime.isModulePackageAllowed(moduleId, target.packageName?.toString())) return@withContext false
                        val currentText = ctx.nodes.effectiveInputText(target)
                        val newText = SessionTextHelper.resolveDeferredInsertText(currentText, session.trigger, plan.joinedText)
                        val wrote = ctx.editor.replaceText(target, newText, moduleId = moduleId, logCtx = "fgm")
                        if (wrote) ctx.editor.recordUndo(precedingText, curSourceId)
                        wrote
                    }
                    if (ok) {
                        for (r in plan.records) {
                            ctx.sessionManager.discard(r.session.id)
                            SessionNotificationHelper.cancel(ctx.service.applicationContext, r.session.notificationId)
                        }
                        ctx.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        val msg = ctx.service.getString(R.string.toast_fg_merged, plan.records.size)
                        ctx.showToast(msg)
                        ctx.statsManager.recordUsage(session.commandName)
                        ctx.statsManager.recordUsage(firstSession.commandName)
                        true to msg
                    } else {
                        ctx.performHapticFeedback(HapticFeedbackConstants.REJECT)
                        ctx.showToast(ctx.service.getString(R.string.toast_replace_failed))
                        false to "write_failed"
                    }
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { ctx.editor.recycleIfUnowned(target) }
        }
    }

    suspend fun performSdkClipboardSet(moduleId: String, sessionId: String?, text: String): Pair<Boolean, String?> =
        withContext(Dispatchers.IO) {
            if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) return@withContext false to "paused"
            val activePkg = sessionId?.let { ctx.sessionManager.getLiveState(it)?.originPackage }
                ?: ctx.nodes.readActiveWindowPackage()
            if (!ctx.moduleRuntime.isModulePackageAllowed(moduleId, activePkg)) return@withContext false to "disallowed"
            try {
                ctx.editor.cancelPendingClipRestore()
                if (!setClipboardText(ctx.service, "Rei", text)) return@withContext false to "clipboard_failed"
                ctx.editor.lastCopiedText = text
                ctx.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                true to null
            } catch (_: Exception) {
                false to "clipboard_failed"
            }
        }
}
