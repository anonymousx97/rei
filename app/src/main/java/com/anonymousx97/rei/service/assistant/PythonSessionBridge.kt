package com.anonymousx97.rei.service.assistant

import android.os.Looper
import com.anonymousx97.rei.py.HostBridge
import com.anonymousx97.rei.py.SessionBridgeActions
import com.anonymousx97.rei.service.OverlayToast
import com.anonymousx97.rei.service.OverlayWindowSupport
import com.anonymousx97.rei.service.PromptStyle
import com.anonymousx97.rei.service.ScreenshotCaptureResult
import com.anonymousx97.rei.service.SnapshotBounds
import com.anonymousx97.rei.service.assistant.session.SessionComposerOps
import com.anonymousx97.rei.service.assistant.session.SessionContextOps
import com.anonymousx97.rei.service.assistant.session.SessionInsertOps
import com.anonymousx97.rei.service.assistant.session.SessionSendOps
import com.anonymousx97.rei.session.ChatFingerprintMatcher
import com.anonymousx97.rei.session.ContextMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Wires Kotlin [SessionBridgeActions] invoked by `HostBridge` from Python background threads
 * into the modular `service/assistant/` helpers and session runners.
 */
internal fun buildPythonSessionActions(
    ctx: SessionContextOps,
    insertOps: SessionInsertOps,
    sendOps: SessionSendOps,
    composerOps: SessionComposerOps,
    screenshotCapture: ScreenshotCapture,
    overlayToast: OverlayToast,
    imeCommiter: ImeMediaCommiter
): SessionBridgeActions = object : SessionBridgeActions {
    override fun captureScreenshot(
        bounds: SnapshotBounds?,
        moduleId: String?,
        quality: Int
    ): ScreenshotCaptureResult =
        screenshotCapture.captureToMem(bounds, moduleId, null, quality)

    override fun memShareUri(
        moduleId: String?,
        memId: String,
        targetPackage: String?
    ): Pair<String?, String?> = ctx.app.shareMemUri(moduleId, memId, targetPackage)

    override fun memShareIntent(
        moduleId: String?,
        memId: String,
        targetPackage: String?,
        caption: String?
    ): String = ctx.app.shareMemIntent(moduleId, memId, targetPackage, caption)

    override fun memRenderCard(moduleId: String?, specJson: String): String =
        ctx.app.renderCardToMem(moduleId, specJson)

    override fun nowPlaying(moduleId: String?, includeArt: Boolean): String =
        ctx.app.readNowPlaying(moduleId, includeArt)

    override fun imeCommitMedia(
        moduleId: String?,
        memId: String,
        mimeType: String,
        targetPackage: String?,
        description: String?
    ): String = imeCommiter.commitMedia(moduleId, memId, mimeType, targetPackage, description)

    override suspend fun imeCommitMediaSuspend(
        moduleId: String?,
        memId: String,
        mimeType: String,
        targetPackage: String?,
        description: String?
    ): String = imeCommiter.promptImeMutex.withLock {
        withContext(Dispatchers.IO) {
            imeCommiter.commitMedia(moduleId, memId, mimeType, targetPackage, description)
        }
    }

    override fun clipboardSet(moduleId: String?, sessionId: String?, text: String): String =
        runBlocking { clipboardSetSuspend(moduleId, sessionId, text) }

    override suspend fun clipboardSetSuspend(moduleId: String?, sessionId: String?, text: String): String {
        val (ok, err) = composerOps.performSdkClipboardSet(moduleId.orEmpty(), sessionId.orEmpty(), text)
        return if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapSessionErrCode(err), err ?: "clipboard_failed")
    }

    override fun clipboardLast(): String? =
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) null else ctx.editor.lastCopiedText

    override fun jobsSummary(): String {
        ctx.app.sweepAndNotifyExpired()
        return ctx.sessionManager.formatJobsSummary()
    }

    override fun toast(message: String) {
        val anchor = if (!ctx.isDestroyed() && Looper.myLooper() != Looper.getMainLooper()) {
            PromptAnchorResolver.resolve(ctx.service, ctx.screenBridge, null)
        } else {
            null
        }
        ctx.handler.post {
            if (!ctx.isDestroyed()) overlayToast.show(message.take(200), anchor)
        }
    }

    override fun ctxIsSameChat(moduleId: String?, sessionId: String): String {
        val state = ctx.sessionManager.getLiveState(sessionId)
        if (state == null || ctx.isDestroyed() || ctx.securityGuard.isPaused()) {
            return HostBridge.okJson("MISMATCH")
        }
        val cur = ctx.capturePassiveContext(ctx.nodes.readActiveWindowPackage(), moduleId)
        val res = ChatFingerprintMatcher.compare(state.fingerprint, cur.fingerprint)
        state.contextChanged.set(res != ContextMatch.STRONG)
        return HostBridge.okJson(res.name)
    }

    override fun ctxIsContextChanged(sessionId: String): Boolean =
        ctx.sessionManager.getLiveState(sessionId)?.contextChanged?.get() ?: true

    override fun ctxInsert(moduleId: String?, sessionId: String, text: String, clearInput: Boolean, markDone: Boolean): String =
        runBlocking { ctxInsertSuspend(moduleId, sessionId, text, clearInput, markDone) }

    override suspend fun ctxInsertSuspend(moduleId: String?, sessionId: String, text: String, clearInput: Boolean, markDone: Boolean): String {
        val (ok, reason) = insertOps.performCtxInsert(sessionId, moduleId.orEmpty(), text, clearInput, markDone)
        return if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapSessionErrCode(reason), reason ?: "insert_failed")
    }

    override fun ctxSend(moduleId: String?, sessionId: String, text: String, clearInput: Boolean, markDone: Boolean, replyOverrideJson: String?, confirm: Boolean): String =
        runBlocking { ctxSendSuspend(moduleId, sessionId, text, clearInput, markDone, replyOverrideJson, confirm) }

    override suspend fun ctxSendSuspend(moduleId: String?, sessionId: String, text: String, clearInput: Boolean, markDone: Boolean, replyOverrideJson: String?, confirm: Boolean): String {
        val (ok, reason) = sendOps.performCtxSend(sessionId, moduleId.orEmpty(), text, clearInput, markDone, replyOverrideJson, confirm)
        return if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapSessionErrCode(reason), reason ?: "send_failed")
    }

    override fun ctxNotify(moduleId: String?, sessionId: String, text: String, clearInput: Boolean, markDone: Boolean, editId: String?): String =
        runBlocking { ctxNotifySuspend(moduleId, sessionId, text, clearInput, markDone, editId) }

    override suspend fun ctxNotifySuspend(moduleId: String?, sessionId: String, text: String, clearInput: Boolean, markDone: Boolean, editId: String?): String {
        val (id, reason) = composerOps.performCtxNotify(sessionId, moduleId.orEmpty(), text, clearInput, markDone, editId)
        return if (id != null) HostBridge.okJson(id) else HostBridge.errJson(mapSessionErrCode(reason), reason ?: "notify_failed")
    }

    override fun ctxClearInput(moduleId: String?, sessionId: String): String =
        runBlocking { ctxClearInputSuspend(moduleId, sessionId) }

    override suspend fun ctxClearInputSuspend(moduleId: String?, sessionId: String): String {
        val (ok, reason) = composerOps.performCtxClearInput(sessionId, moduleId.orEmpty())
        return if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapSessionErrCode(reason), reason ?: "clear_failed")
    }

    override fun ctxSetText(moduleId: String?, sessionId: String, text: String, undoText: String?): String =
        runBlocking { ctxSetTextSuspend(moduleId, sessionId, text, undoText) }

    override suspend fun ctxSetTextSuspend(moduleId: String?, sessionId: String, text: String, undoText: String?): String {
        val (ok, reason) = composerOps.performCtxSetText(sessionId, moduleId.orEmpty(), text, undoText)
        return if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapSessionErrCode(reason), reason ?: "set_text_failed")
    }

    override fun ctxPaste(moduleId: String?, sessionId: String, keepPrefix: String, undoText: String?): String =
        runBlocking { ctxPasteSuspend(moduleId, sessionId, keepPrefix, undoText) }

    override suspend fun ctxPasteSuspend(moduleId: String?, sessionId: String, keepPrefix: String, undoText: String?): String {
        val (ok, reason) = composerOps.performCtxPaste(sessionId, moduleId.orEmpty(), keepPrefix, undoText)
        return if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapSessionErrCode(reason), reason ?: "paste_failed")
    }

    override fun ctxUndo(moduleId: String?, sessionId: String, currentText: String): String =
        runBlocking { ctxUndoSuspend(moduleId, sessionId, currentText) }

    override suspend fun ctxUndoSuspend(moduleId: String?, sessionId: String, currentText: String): String {
        val (ok, reason) = composerOps.performCtxUndo(sessionId, moduleId.orEmpty(), currentText)
        return if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapSessionErrCode(reason), reason ?: "undo_failed")
    }

    override fun ctxFg(moduleId: String?, sessionId: String, precedingText: String): String =
        runBlocking { ctxFgSuspend(moduleId, sessionId, precedingText) }

    override suspend fun ctxFgSuspend(moduleId: String?, sessionId: String, precedingText: String): String {
        val (ok, msg) = composerOps.performCtxFg(sessionId, moduleId.orEmpty(), precedingText)
        return if (ok) HostBridge.okJson(msg ?: "") else HostBridge.errJson(mapSessionErrCode(msg), msg ?: "fg_failed")
    }

    override fun ctxDisplay(sessionId: String, text: String, current: Double, total: Double) {
        val anchor = if (!ctx.isDestroyed() &&
            !ctx.floatingPillOverlay.hasOwner(sessionId) &&
            Looper.myLooper() != Looper.getMainLooper()
        ) {
            val targetPkg = ctx.sessionManager.getLiveState(sessionId)?.originPackage
            PromptAnchorResolver.resolve(ctx.service, ctx.screenBridge, null, targetPkg)
        } else {
            null
        }
        ctx.floatingPillOverlay.showDisplay(sessionId, text, current, total, anchor = anchor)
    }

    override fun ctxDisplayHide(sessionId: String) {
        ctx.leaseWatchdog.release("display", sessionId)
        ctx.floatingPillOverlay.dismissDisplay(sessionId)
    }

    override fun ctxCommitSend(ownerId: String, moduleId: String?, sessionId: String, sendRef: Int, expectedText: String): String =
        runBlocking { ctxCommitSendSuspend(ownerId, moduleId, sessionId, sendRef, expectedText) }

    override suspend fun ctxCommitSendSuspend(ownerId: String, moduleId: String?, sessionId: String, sendRef: Int, expectedText: String): String {
        val (ok, reason) = sendOps.performCtxCommitSend(ownerId, moduleId.orEmpty(), sessionId, sendRef, expectedText)
        return if (ok) HostBridge.okJson(true) else HostBridge.errJson(mapSessionErrCode(reason), reason ?: "send_click_failed")
    }

    override fun showNotification(moduleId: String?, specJson: String): String =
        ctx.app.showCustomNotification(specJson)

    override fun cancelNotification(notifId: Int): String =
        ctx.app.cancelCustomNotification(notifId)

    override suspend fun showDialogSuspend(moduleId: String?, specJson: String): String =
        imeCommiter.promptImeMutex.withLock {
            withContext(Dispatchers.IO) {
                showDialog(moduleId, specJson)
            }
        }

    override fun showDialog(moduleId: String?, specJson: String): String {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) {
            return HostBridge.errJson(HostBridge.CODE_PAUSED, "paused")
        }
        val pausedCheck = { ctx.isDestroyed() || ctx.securityGuard.isPaused() }
        val promptAnchor = ctx.promptOverlay.peekNextPromptAnchor(moduleId)
            ?: if (Looper.myLooper() != Looper.getMainLooper()) {
                PromptAnchorResolver.resolve(ctx.service, ctx.screenBridge, null)
            } else {
                PromptStyle.PromptAnchor(input = null, window = null, isFloating = false)
            }
        val requestedVia = try {
            org.json.JSONObject(specJson).optString("via", "auto").trim().lowercase()
        } catch (_: Exception) {
            "auto"
        }
        val choice = when (requestedVia) {
            "overlay" -> showViaOverlay(specJson, promptAnchor, pausedCheck)
            "ime" -> showViaIme(specJson, promptAnchor, pausedCheck)
            else -> if (promptAnchor.isFloating) {
                showViaOverlay(specJson, promptAnchor, pausedCheck)
            } else {
                showViaIme(specJson, promptAnchor, pausedCheck)
            }
        }
        return HostBridge.okJson(choice)
    }

    /** Shows confirmation inside `MediaImeService`, falling back to [showViaOverlay] if unavailable. */
    private fun showViaIme(
        specJson: String,
        promptAnchor: PromptStyle.PromptAnchor,
        pausedCheck: () -> Boolean
    ): String? {
        val (handledByIme, imeChoice) = imeCommiter.showPrompt(
            specJson = specJson,
            preResolvedAnchor = null,
            isPaused = pausedCheck
        )
        return if (handledByIme) imeChoice else showViaOverlay(specJson, promptAnchor, pausedCheck)
    }

    /** Shows confirmation inside the app-bounded [com.anonymousx97.rei.service.PromptOverlay]. */
    private fun showViaOverlay(
        specJson: String,
        promptAnchor: PromptStyle.PromptAnchor,
        pausedCheck: () -> Boolean
    ): String? {
        ctx.promptOverlay.setNextPromptAnchor(promptAnchor)
        return try {
            ctx.promptOverlay.showDialog(specJson, pausedCheck)
        } finally {
            ctx.promptOverlay.setNextPromptAnchor(null)
        }
    }

    override fun jobSchedule(moduleId: String?, specJson: String): String = ctx.app.scheduleJobFromJson(specJson)

    override fun overlayDraw(ownerId: String, moduleId: String?, specJson: String): String {
        if (ctx.isDestroyed() || ctx.securityGuard.isPaused()) {
            return HostBridge.errJson(HostBridge.CODE_PAUSED, "paused")
        }
        val targetPkg = ctx.sessionManager.getLiveState(ownerId)?.originPackage
        val anchor = PromptAnchorResolver.resolve(ctx.service, ctx.screenBridge, null, targetPkg)
        val (ok, err) = ctx.pluginOverlayHost.draw(
            ownerId = ownerId.ifBlank { null },
            moduleId = moduleId,
            specJson = specJson,
            anchor = anchor
        )
        return if (ok) HostBridge.okJson(true) else HostBridge.errJson(HostBridge.CODE_ACTION_FAILED, err ?: "overlay_failed")
    }

    override fun overlayDismiss(overlayId: String): String {
        ctx.leaseWatchdog.release("overlay", overlayId)
        return HostBridge.okJson(ctx.pluginOverlayHost.dismiss(overlayId))
    }

    override fun overlayCanDraw(): String =
        HostBridge.okJson(OverlayWindowSupport.canDrawOverlays(ctx.service))

    override fun leasePing(kind: String, key: String) {
        if (!ctx.isDestroyed() && !ctx.securityGuard.isPaused()) {
            ctx.leaseWatchdog.ping(kind, key)
        }
    }

    override fun jobRunNow(moduleId: String?, taskId: String, argsJson: String, kwargsJson: String): String =
        ctx.app.runTaskNow(taskId, argsJson, kwargsJson)

    override fun jobList(): String = ctx.app.listJobsJson()

    override fun jobCancel(jobId: String): String = HostBridge.okJson(ctx.app.taskScheduler.cancel(jobId))

    override fun jobSetPaused(jobId: String, paused: Boolean): String =
        HostBridge.okJson(ctx.app.taskScheduler.setPaused(jobId, paused))

    override fun deviceControl(moduleId: String?, action: String, argJson: String?): String =
        ctx.app.executeDeviceControl(action, argJson)

    override fun maxGlobalRamBytes(): Long? = ctx.app.ramPolicy.getMaxRamBytes()

    override fun externalGlobalRamBytes(): Long = ctx.app.currentNonMemRamBytes()

    override fun externalModuleRamBytes(moduleId: String): Long =
        ctx.sessionManager.modulePayloadBytes(moduleId)
}

internal fun mapSessionErrCode(reason: String?): String = when {
    reason == null -> HostBridge.CODE_ACTION_FAILED
    reason == "paused" -> HostBridge.CODE_PAUSED
    reason == "send_rejected" -> HostBridge.CODE_SEND_REJECTED
    reason == "main_thread" -> HostBridge.CODE_MAIN_THREAD
    reason == "disallowed" || reason == "app not allowed" -> HostBridge.CODE_APP_NOT_ALLOWED
    reason == "password_field" -> HostBridge.CODE_PASSWORD_BLOCKED
    reason == "missing" || reason == "done" -> HostBridge.CODE_SESSION_EXPIRED
    reason == "input_changed" -> HostBridge.CODE_INPUT_CHANGED
    reason == "quota_evicted" -> HostBridge.CODE_QUOTA_EXCEEDED
    reason.startsWith("context_mismatch") || reason == "deferred" -> HostBridge.CODE_CONTEXT_MISMATCH
    reason.startsWith("reply_attach_failed") -> HostBridge.CODE_REPLY_FAILED
    reason.contains("SEND") -> HostBridge.CODE_SEND_NOT_ENABLED
    else -> HostBridge.CODE_ACTION_FAILED
}
