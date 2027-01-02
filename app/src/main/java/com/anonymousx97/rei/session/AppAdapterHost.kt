package com.anonymousx97.rei.session

import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.module.ModuleLimits
import com.anonymousx97.rei.py.PythonWorkerClient
import com.anonymousx97.rei.py.SnapshotEncoder
import com.anonymousx97.rei.service.ScreenSnapshot
import java.io.Closeable

/**
 * Delegates per-app Python context adapters (`filesDir/python/adapters/<pkg>.py`) to
 * [PythonHost] (`sdk.loader.call_adapter`).
 *
 * Security invariants enforced by [com.anonymousx97.rei.py.HostBridge] + `sdk.loader`:
 * - `extract_context()` and `before_send()` run read-only.
 * - `before_insert()` allows only `SCROLL_FORWARD`/`SCROLL_BACKWARD` and gestures.
 * - `click_send()` can only click via `HostBridge.ctxCommitSend(...)`, which re-verifies
 *   Pause, Allowlist, opt-in `SEND`, `STRONG` chat match, `!isPassword`, and unchanged input.
 * - Never call any method on the main thread.
 */
internal class AppAdapterHost(
    private val pythonHost: PythonWorkerClient,
    private val isHostBlocked: () -> Boolean = { false }
) : Closeable {

    fun captureContext(
        packageName: String?,
        moduleId: String? = null,
        preCaptured: ScreenSnapshot? = null
    ): ChatSnapshotData {
        val pkg = packageName?.takeIf { it.isNotBlank() }
            ?: return ChatSnapshotData(CapturedContext(ChatFingerprint.generic("")))
        if (isHostBlocked() || !ModuleLimits.isValidPackageName(pkg)) {
            return ChatSnapshotData(CapturedContext(ChatFingerprint.generic(pkg)))
        }
        val rawJson = if (preCaptured != null) {
            // Preserve node ref/parent relationships required by adapter row & header parsing.
            val snapJson = SnapshotEncoder.encode(preCaptured, includeRef = true).toString()
            pythonHost.callAdapter(pkg, "extract_context", snapJson)
        } else {
            pythonHost.callAdapter(pkg, "extract_context")
        }
        if (rawJson == null) logAdapterErrorIfAny(pkg, "extract_context")
        return ChatFingerprintParser.fromAdapterJson(pkg, rawJson)
    }

    /**
     * Prompts the user via the adapter's `confirm_send()` (or `sdk.dialog.default_confirm_send()`
     * when no adapter hook exists). Returns `choice to finalText` where `choice` is `"allow"`,
     * `"insert"`, or `"reject"` (fail-closed).
     */
    fun confirmSend(session: BotSession, text: String): Pair<String, String> {
        val pkg = session.originPackage
        if (isHostBlocked() || !ModuleLimits.isValidPackageName(pkg)) return "reject" to text
        val chatLabel = session.fingerprint.key ?: pkg
        val adapterChoice = pythonHost.callAdapter(
            pkg,
            "confirm_send",
            session.commandName,
            text,
            chatLabel,
            session.replyMetaJson
        )
        val raw = adapterChoice ?: pythonHost.callSdk(
            "sdk.dialog",
            "default_confirm_send",
            session.commandName,
            text,
            chatLabel,
            session.replyMetaJson
        ) ?: return "reject" to text
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            return try {
                val obj = org.json.JSONObject(trimmed)
                val choice = obj.optString("choice", "reject")
                val edited = if (obj.has("text") && !obj.isNull("text")) obj.optString("text", text) else text
                val safeChoice = when (choice) {
                    "allow", "insert" -> choice
                    else -> "reject"
                }
                safeChoice to edited
            } catch (_: Exception) {
                "reject" to text
            }
        }
        return when (trimmed) {
            "allow", "insert" -> trimmed to text
            else -> "reject" to text
        }
    }

    /** Captures opaque adapter-defined Send state before writing text (Kotlin never parses it). */
    fun beforeSend(packageName: String?): String? {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return null
        if (isHostBlocked() || !ModuleLimits.isValidPackageName(pkg)) return null
        val raw = pythonHost.callAdapter(pkg, "before_send")
        if (raw == null) logAdapterErrorIfAny(pkg, "before_send")
        return raw
    }

    /**
     * Asks the app adapter to wait for/locate its Send button and trigger `HostBridge.ctxCommitSend`.
     * Returns `true to null` on `"sent"`, otherwise `false to reason`.
     */
    fun clickSend(
        session: BotSession,
        expectedText: String,
        preStateJson: String?
    ): Pair<Boolean, String?> {
        val pkg = session.originPackage
        if (isHostBlocked() || !ModuleLimits.isValidPackageName(pkg)) return false to "paused"
        val result = pythonHost.callAdapter(
            pkg,
            "click_send",
            session.id,
            session.moduleId,
            expectedText,
            preStateJson
        )
        if (result == null) {
            logAdapterErrorIfAny(pkg, "click_send")
            return false to "no_send_adapter"
        }
        val trimmed = result.trim()
        if (trimmed == "sent") return true to null
        if (trimmed.startsWith("{")) {
            val code = try {
                val obj = org.json.JSONObject(trimmed)
                obj.optString("code", "").ifBlank { obj.optString("reason", "send_click_failed") }
            } catch (_: Exception) {
                "send_click_failed"
            }
            return false to code
        }
        return false to trimmed
    }

    private fun logAdapterErrorIfAny(pkg: String, fn: String) {
        val trace = pythonHost.callSdk("sdk.loader", "get_error_trace", "adapter:$pkg") ?: return
        val summary = trace.trim().lineSequence().lastOrNull().orEmpty().take(120)
        if (summary.isNotEmpty()) {
            LogBuffer.log("Adapter", "$fn error pkg=$pkg err=$summary")
        }
    }

    fun beforeInsert(
        session: BotSession,
        budgetMs: Long
    ): String {
        val pkg = session.originPackage
        if (isHostBlocked() || !ModuleLimits.isValidPackageName(pkg)) return "context_lost"
        val replyJson = session.replyMetaJson ?: return "attached"
        val clampedBudget = budgetMs.coerceIn(0L, 3_000L).toInt()
        return pythonHost.callAdapter(
            pkg,
            "before_insert",
            session.fingerprint.key.orEmpty(),
            session.fingerprint.kind.orEmpty(),
            replyJson,
            clampedBudget
        ) ?: "warn:not_found"
    }

    override fun close() = Unit
}
