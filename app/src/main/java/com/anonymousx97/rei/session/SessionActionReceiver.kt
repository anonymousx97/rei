package com.anonymousx97.rei.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.anonymousx97.rei.R
import com.anonymousx97.rei.ReiApp
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.service.assistant.setClipboardText
import org.json.JSONObject

/**
 * Non-exported receiver for deferred session notification actions (`Insert`, `Copy`, swipe discard)
 * and the optional `"Dump Screen"` helper notification action.
 *
 * Uses [ReiApp.submitReceiverWork] (bounded pool + timeout-guarded `goAsync()`) so
 * receiver callbacks never spawn raw threads or block the main thread on Python/Binder IPC.
 */
class SessionActionReceiver : BroadcastReceiver() {

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun toastAsync(ctx: Context, text: CharSequence) {
        val appCtx = ctx.applicationContext
        mainHandler.post {
            try {
                Toast.makeText(appCtx, text, Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
            }
        }
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        val app = ctx.applicationContext as? ReiApp ?: return

        if (action == SessionNotificationHelper.ACTION_DUMP_SCREEN) {
            if (app.securityGuard.isPaused()) {
                Toast.makeText(ctx, R.string.toast_session_paused, Toast.LENGTH_SHORT).show()
                return
            }
            if (!app.serviceBridge.requestNotificationDump()) {
                Toast.makeText(ctx, R.string.toast_dump_failed, Toast.LENGTH_SHORT).show()
            }
            return
        }

        if (action == SessionNotificationHelper.ACTION_CUSTOM_BTN ||
            action == SessionNotificationHelper.ACTION_CUSTOM_TAP ||
            action == SessionNotificationHelper.ACTION_CUSTOM_DISMISS
        ) {
            val notifId = intent.getIntExtra(SessionNotificationHelper.EXTRA_CUSTOM_NOTIF_ID, -1)
            if (notifId <= 0) return
            val eventKind = when (action) {
                SessionNotificationHelper.ACTION_CUSTOM_TAP -> "tap"
                SessionNotificationHelper.ACTION_CUSTOM_DISMISS -> "dismiss"
                else -> "button"
            }
            val actionId = intent.getStringExtra(SessionNotificationHelper.EXTRA_CUSTOM_ACTION_ID).orEmpty()
            if (eventKind != "dismiss" && app.securityGuard.isPaused()) {
                Toast.makeText(ctx, R.string.toast_session_paused, Toast.LENGTH_SHORT).show()
                return
            }
            app.submitReceiverWork(goAsync()) {
                try {
                    if (app.pythonHost.bootstrapSdk()) {
                        val raw = app.pythonHost.dispatchNotificationCallback(notifId, eventKind, actionId)
                        if (raw != null && !JSONObject(raw).optBoolean("ok", true)) {
                            LogBuffer.log("Notif", "callback error id=$notifId kind=$eventKind")
                        }
                    }
                } catch (e: Exception) {
                    LogBuffer.log("Notif", "callback exception id=$notifId (${e.javaClass.simpleName})")
                }
            }
            return
        }

        val sessionId = intent.getStringExtra(SessionNotificationHelper.EXTRA_SESSION_ID)
            ?.takeIf { it.isNotBlank() } ?: return
        val staleNotificationId = intent.getIntExtra(SessionNotificationHelper.EXTRA_NOTIFICATION_ID, -1)
        val manager = app.sessionManager

        app.submitReceiverWork(goAsync()) {
            app.sweepAndNotifyExpired()
            when (action) {
                SessionNotificationHelper.ACTION_DISCARD -> {
                    val removed = manager.discard(sessionId)
                    if (removed != null) {
                        SessionNotificationHelper.cancel(app, removed.session.notificationId)
                        LogBuffer.log("Session", "discarded id=${sessionId.take(8)}")
                    } else if (staleNotificationId > 0) {
                        SessionNotificationHelper.cancel(app, staleNotificationId)
                    }
                }

                SessionNotificationHelper.ACTION_COPY -> {
                    val ready = manager.getReadyResult(sessionId)
                    if (ready == null) {
                        if (staleNotificationId > 0) SessionNotificationHelper.cancel(app, staleNotificationId)
                        toastAsync(app, app.getString(R.string.toast_session_expired))
                        return@submitReceiverWork
                    }
                    val (session, resultText) = ready
                    try {
                        if (!setClipboardText(app, "Rei Result", resultText, sensitive = true)) {
                            toastAsync(app, app.getString(R.string.toast_clipboard_failed))
                            return@submitReceiverWork
                        }
                        manager.discard(sessionId)
                        SessionNotificationHelper.cancel(app, session.notificationId)
                        LogBuffer.log("Session", "copied id=${sessionId.take(8)}")
                        toastAsync(app, app.getString(R.string.toast_copied))
                    } catch (_: Exception) {
                        toastAsync(app, app.getString(R.string.toast_clipboard_failed))
                    }
                }

                SessionNotificationHelper.ACTION_SEND -> {
                    val ready = manager.getReadyResult(sessionId)
                    if (ready == null) {
                        if (staleNotificationId > 0) SessionNotificationHelper.cancel(app, staleNotificationId)
                        toastAsync(app, app.getString(R.string.toast_session_expired))
                        return@submitReceiverWork
                    }
                    if (!ready.first.allowSendAction) {
                        toastAsync(app, app.getString(R.string.toast_send_kept_reason, "not_send_session"))
                        return@submitReceiverWork
                    }
                    if (app.securityGuard.isPaused()) {
                        toastAsync(app, app.getString(R.string.toast_session_paused))
                        return@submitReceiverWork
                    }
                    if (!manager.requestSend(sessionId)) {
                        toastAsync(app, app.getString(R.string.toast_session_open_original))
                    }
                }

                SessionNotificationHelper.ACTION_INSERT -> {
                    val ready = manager.getReadyResult(sessionId)
                    if (ready == null) {
                        if (staleNotificationId > 0) SessionNotificationHelper.cancel(app, staleNotificationId)
                        toastAsync(app, app.getString(R.string.toast_session_expired))
                        return@submitReceiverWork
                    }
                    if (app.securityGuard.isPaused()) {
                        toastAsync(app, app.getString(R.string.toast_session_paused))
                        return@submitReceiverWork
                    }
                    if (!manager.requestInsert(sessionId)) {
                        toastAsync(app, app.getString(R.string.toast_session_open_original))
                    }
                }
            }
        }
    }
}
