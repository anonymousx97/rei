package com.anonymousx97.rei.service.assistant

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import com.anonymousx97.rei.ReiApp
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.py.HostBridge
import com.anonymousx97.rei.service.MediaImeService
import com.anonymousx97.rei.service.PromptStyle
import com.anonymousx97.rei.service.ime.Dialog
import com.anonymousx97.rei.service.ime.ImeCommon
import com.anonymousx97.rei.service.ime.Sticker
import kotlinx.coroutines.sync.Mutex

/**
 * Coordinates guarded `MediaImeService` swaps by delegating to `service/ime/`
 * ([Sticker] for media/stickers, [Dialog] for docked Rei confirmation panels).
 */
internal class ImeMediaCommiter(
    private val service: AccessibilityService,
    private val handler: Handler,
    private val appProvider: () -> ReiApp?,
    private val isDestroyed: () -> Boolean
) {
    private val swapLock = Any()

    /** Serializes all IME swaps (`commitMedia`, `Dialog.showPrompt`) and fallback `PromptOverlay` dialogs FIFO. */
    internal val promptImeMutex = Mutex()

    @Volatile
    private var activePreviousIme: String? = null

    fun attachRecoveryHook() {
        MediaImeService.onRevertFallback = { prev ->
            handler.post { ImeCommon.switchImeCompat(service, prev, clearPending = true) }
        }
    }

    fun detachRecoveryHook() {
        MediaImeService.onRevertFallback = null
    }

    fun recoverPendingImeIfAny() {
        val pending = ImeCommon.readPendingImeRestore(service) ?: return
        val ourIme = ImeCommon.ourImeId(service)
        val current = ImeCommon.currentDefaultImeId(service)
        if (ImeCommon.isSameIme(current, ourIme) && !ImeCommon.isSameIme(pending, ourIme)) {
            handler.post {
                val ok = ImeCommon.switchImeCompat(service, pending, clearPending = true)
                LogBuffer.log("IME", "recovered pending ime ok=$ok")
            }
        } else {
            ImeCommon.clearPendingImeRestore(service)
        }
    }

    fun forceRevertIfActive() {
        Sticker.pendingCommit = null
        Dialog.pendingPrompt = null
        val prev = activePreviousIme ?: ImeCommon.readPendingImeRestore(service) ?: return
        activePreviousIme = null
        if (!ImeCommon.isSameIme(prev, ImeCommon.ourImeId(service))) {
            handler.post { ImeCommon.switchImeCompat(service, prev, clearPending = true) }
        }
    }

    fun commitMedia(
        moduleId: String?,
        memId: String,
        mimeType: String,
        targetPackage: String?,
        description: String?
    ): String {
        val app = appProvider() ?: return HostBridge.errJson(HostBridge.CODE_SERVICE_DISCONNECTED, "service_disconnected")
        if (isDestroyed() || app.securityGuard.isPaused()) {
            return HostBridge.errJson(HostBridge.CODE_PAUSED, "paused")
        }
        return Sticker.commitMedia(
            service = service,
            handler = handler,
            app = app,
            swapLock = swapLock,
            onActiveImeChanged = { activePreviousIme = it },
            moduleId = moduleId,
            memId = memId,
            mimeType = mimeType,
            targetPackage = targetPackage,
            description = description
        )
    }

    /** Shows the IME confirmation panel with Kotlin-resolved anchor bounds — never bounds from Python. */
    fun showPrompt(
        specJson: String,
        preResolvedAnchor: PromptStyle.PromptAnchor? = null,
        isPaused: () -> Boolean
    ): Pair<Boolean, String?> {
        if (isDestroyed() || isPaused()) return true to null
        val screenBridge = appProvider()?.serviceBridge?.screenBridge
        return Dialog.showPrompt(
            service = service,
            screenBridge = screenBridge,
            handler = handler,
            swapLock = swapLock,
            onActiveImeChanged = { activePreviousIme = it },
            specJson = specJson,
            preResolvedAnchor = preResolvedAnchor,
            isPaused = isPaused
        )
    }
}
