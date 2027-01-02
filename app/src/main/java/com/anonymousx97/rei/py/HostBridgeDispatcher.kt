package com.anonymousx97.rei.py

import com.anonymousx97.rei.py.PyRpcChannel.Companion.optBool
import com.anonymousx97.rei.py.PyRpcChannel.Companion.optDouble
import com.anonymousx97.rei.py.PyRpcChannel.Companion.optInt
import com.anonymousx97.rei.py.PyRpcChannel.Companion.optLong
import com.anonymousx97.rei.py.PyRpcChannel.Companion.optString
import com.anonymousx97.rei.py.PyRpcChannel.Companion.optStringOrNull
import org.json.JSONArray

/**
 * Exhaustive, reflection-free dispatcher mapping incoming `:python` RPC calls to [HostBridge].
 * Keeps all security invariants enforced strictly in the main process (`p1`).
 */
internal class HostBridgeDispatcher(private val bridge: HostBridge) {
    suspend fun dispatchSuspend(method: String, a: JSONArray): Any? = when (method) {
        "imeCommitMedia" -> bridge.imeCommitMediaSuspend(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2),
            optStringOrNull(a, 3), optStringOrNull(a, 4)
        )
        "clipboardSet" -> bridge.clipboardSetSuspend(optStringOrNull(a, 0), optStringOrNull(a, 1), optString(a, 2))
        "ctxInsert" -> bridge.ctxInsertSuspend(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2), optBool(a, 3), optBool(a, 4)
        )
        "ctxSend" -> bridge.ctxSendSuspend(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2),
            optBool(a, 3), optBool(a, 4), optStringOrNull(a, 5), optBool(a, 6, true)
        )
        "ctxNotify" -> bridge.ctxNotifySuspend(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2),
            optBool(a, 3), optBool(a, 4), optStringOrNull(a, 5)
        )
        "ctxClearInput" -> bridge.ctxClearInputSuspend(optStringOrNull(a, 0), optString(a, 1))
        "ctxSetText" -> bridge.ctxSetTextSuspend(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2), optStringOrNull(a, 3)
        )
        "ctxPaste" -> bridge.ctxPasteSuspend(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2), optStringOrNull(a, 3)
        )
        "ctxUndo" -> bridge.ctxUndoSuspend(optStringOrNull(a, 0), optString(a, 1), optString(a, 2))
        "ctxFg" -> bridge.ctxFgSuspend(optStringOrNull(a, 0), optString(a, 1), optString(a, 2))
        "ctxCommitSend" -> bridge.ctxCommitSendSuspend(
            optString(a, 0), optStringOrNull(a, 1), optString(a, 2), optInt(a, 3), optString(a, 4)
        )
        "showDialog" -> bridge.showDialogSuspend(optStringOrNull(a, 0), optString(a, 1))
        else -> dispatch(method, a)
    }

    fun dispatch(method: String, a: JSONArray): Any? = when (method) {
        "isPaused" -> bridge.isPaused()
        "isContextChanged" -> bridge.isContextChanged(optString(a, 0))
        "isPackageAllowed" -> bridge.isPackageAllowed(optStringOrNull(a, 0), optStringOrNull(a, 1))
        "snapshot" -> bridge.snapshot(
            optString(a, 0), optStringOrNull(a, 1), optStringOrNull(a, 2),
            optBool(a, 3), optBool(a, 4), optInt(a, 5), optInt(a, 6), optBool(a, 7)
        )
        "nodeAction" -> bridge.nodeAction(
            optString(a, 0), optStringOrNull(a, 1), optInt(a, 2), optInt(a, 3),
            optStringOrNull(a, 4), optBool(a, 5)
        )
        "clearRefs" -> {
            bridge.clearRefs(optString(a, 0))
            true
        }
        "globalAction" -> bridge.globalAction(optStringOrNull(a, 0), optInt(a, 1))
        "gesture" -> bridge.gesture(optStringOrNull(a, 0), optString(a, 1), optLong(a, 2))
        "screenshot" -> bridge.screenshot(optStringOrNull(a, 0), optStringOrNull(a, 1), optInt(a, 2))
        "dumpScreen" -> bridge.dumpScreen(optStringOrNull(a, 0), optStringOrNull(a, 1))
        "memInfo" -> bridge.memInfo(optString(a, 0))
        "memList" -> bridge.memList()
        "memDelete" -> bridge.memDelete(optString(a, 0))
        "memShareUri" -> bridge.memShareUri(optStringOrNull(a, 0), optString(a, 1), optStringOrNull(a, 2))
        "memShareIntent" -> bridge.memShareIntent(
            optStringOrNull(a, 0), optString(a, 1), optStringOrNull(a, 2), optStringOrNull(a, 3)
        )
        "memRenderCard" -> bridge.memRenderCard(optStringOrNull(a, 0), optString(a, 1))
        "nowPlaying" -> bridge.nowPlaying(optStringOrNull(a, 0), optBool(a, 1))
        "imeCommitMedia" -> bridge.imeCommitMedia(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2),
            optStringOrNull(a, 3), optStringOrNull(a, 4)
        )
        "clipboardSet" -> bridge.clipboardSet(optStringOrNull(a, 0), optStringOrNull(a, 1), optString(a, 2))
        "clipboardLast" -> bridge.clipboardLast()
        "jobsSummary" -> bridge.jobsSummary()
        "toast" -> {
            bridge.toast(optString(a, 0))
            true
        }
        "logRecord" -> {
            bridge.logRecord(
                optString(a, 0, "Py"),
                optString(a, 1, "INFO"),
                optString(a, 2, ""),
                optBool(a, 3, false),
                optStringOrNull(a, 4)
            )
            true
        }
        "storageList" -> bridge.storageList(optString(a, 0))
        "storageResolve" -> bridge.storageResolve(optString(a, 0))
        "storageReadMem" -> bridge.storageReadMem(optStringOrNull(a, 0), optString(a, 1))
        "storageWriteMedia" -> bridge.storageWriteMedia(optString(a, 0), optString(a, 1))
        "ctxIsSameChat" -> bridge.ctxIsSameChat(optStringOrNull(a, 0), optString(a, 1))
        "ctxInsert" -> bridge.ctxInsert(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2), optBool(a, 3), optBool(a, 4)
        )
        "ctxSend" -> bridge.ctxSend(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2),
            optBool(a, 3), optBool(a, 4), optStringOrNull(a, 5), optBool(a, 6, true)
        )
        "ctxNotify" -> bridge.ctxNotify(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2),
            optBool(a, 3), optBool(a, 4), optStringOrNull(a, 5)
        )
        "ctxClearInput" -> bridge.ctxClearInput(optStringOrNull(a, 0), optString(a, 1))
        "ctxSetText" -> bridge.ctxSetText(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2), optStringOrNull(a, 3)
        )
        "ctxPaste" -> bridge.ctxPaste(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2), optStringOrNull(a, 3)
        )
        "ctxUndo" -> bridge.ctxUndo(optStringOrNull(a, 0), optString(a, 1), optString(a, 2))
        "ctxFg" -> bridge.ctxFg(optStringOrNull(a, 0), optString(a, 1), optString(a, 2))
        "ctxDisplay" -> bridge.ctxDisplay(
            optString(a, 0), optString(a, 1), optDouble(a, 2, -1.0), optDouble(a, 3, -1.0)
        )
        "ctxDisplayHide" -> bridge.ctxDisplayHide(optString(a, 0))
        "ctxCommitSend" -> bridge.ctxCommitSend(
            optString(a, 0), optStringOrNull(a, 1), optString(a, 2), optInt(a, 3), optString(a, 4)
        )
        "showDialog" -> bridge.showDialog(optStringOrNull(a, 0), optString(a, 1))
        "overlayDraw" -> bridge.overlayDraw(optString(a, 0), optStringOrNull(a, 1), optString(a, 2))
        "overlayDismiss" -> bridge.overlayDismiss(optString(a, 0))
        "overlayCanDraw" -> bridge.overlayCanDraw()
        "leasePing" -> {
            bridge.leasePing(optString(a, 0), optString(a, 1))
            true
        }
        "jobSchedule" -> bridge.jobSchedule(optStringOrNull(a, 0), optString(a, 1))
        "jobRunNow" -> bridge.jobRunNow(
            optStringOrNull(a, 0), optString(a, 1), optString(a, 2), optString(a, 3)
        )
        "jobList" -> bridge.jobList()
        "jobCancel" -> bridge.jobCancel(optString(a, 0))
        "jobSetPaused" -> bridge.jobSetPaused(optString(a, 0), optBool(a, 1))
        "deviceControl" -> bridge.deviceControl(optStringOrNull(a, 0), optString(a, 1), optStringOrNull(a, 2))
        "envGet" -> bridge.envGet(optStringOrNull(a, 0), optString(a, 1))
        "envKeys" -> bridge.envKeys(optStringOrNull(a, 0))
        "showNotification" -> bridge.showNotification(optStringOrNull(a, 0), optString(a, 1))
        "cancelNotification" -> bridge.cancelNotification(optInt(a, 0))
        else -> HostBridge.errJson(HostBridge.CODE_INVALID_ARGS, "unknown_host_method")
    }
}
