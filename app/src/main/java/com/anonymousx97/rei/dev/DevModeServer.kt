package com.anonymousx97.rei.dev

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.anonymousx97.rei.backgroundThreadFactory
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.module.ModuleInstallResult
import com.anonymousx97.rei.module.ModuleLimits
import com.anonymousx97.rei.py.JsonLineIo
import com.anonymousx97.rei.service.GestureSpec
import com.anonymousx97.rei.service.parseActionArgsObject
import com.anonymousx97.rei.service.parseGestureStrokes
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Persists Dev Mode settings and random 256-bit bearer token in a dedicated backup-excluded
 * preference file (`dev_mode.xml`). Default is strictly `OFF`.
 */
class DevModeConfig(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    companion object {
        const val PREFS_NAME = "dev_mode"
        const val PREF_ENABLED = "dev_mode_enabled"
        const val PREF_TOKEN = "dev_mode_token"
        const val PREF_PORT = "dev_mode_port"
        const val DEFAULT_PORT = 47832
        private const val TOKEN_BYTES = 32 // 256 bits
        private val secureRandom = SecureRandom()

        fun generateToken(): String {
            val bytes = ByteArray(TOKEN_BYTES)
            secureRandom.nextBytes(bytes)
            val hex = CharArray(bytes.size * 2)
            val alphabet = "0123456789abcdef"
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                hex[i * 2] = alphabet[v ushr 4]
                hex[i * 2 + 1] = alphabet[v and 0x0F]
            }
            return String(hex)
        }

        fun constantTimeEquals(expected: String, provided: String): Boolean {
            if (expected.isEmpty() || provided.isEmpty()) return false
            return MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                provided.toByteArray(Charsets.UTF_8)
            )
        }
    }

    fun isEnabled(): Boolean = try {
        prefs.getBoolean(PREF_ENABLED, false)
    } catch (_: Exception) {
        false
    }

    @Synchronized
    fun setEnabled(enabled: Boolean) {
        if (enabled && readRawToken().isNullOrBlank()) {
            prefs.edit()
                .putString(PREF_TOKEN, generateToken())
                .putBoolean(PREF_ENABLED, true)
                .apply()
        } else {
            prefs.edit().putBoolean(PREF_ENABLED, enabled).apply()
        }
    }

    fun getPort(): Int = try {
        prefs.getInt(PREF_PORT, DEFAULT_PORT).coerceIn(1024, 65535)
    } catch (_: Exception) {
        DEFAULT_PORT
    }

    @Synchronized
    fun getOrCreateToken(): String {
        val existing = readRawToken()
        if (!existing.isNullOrBlank()) return existing
        val created = generateToken()
        prefs.edit().putString(PREF_TOKEN, created).apply()
        return created
    }

    @Synchronized
    fun regenerateToken(): String {
        val created = generateToken()
        prefs.edit().putString(PREF_TOKEN, created).apply()
        return created
    }

    private fun readRawToken(): String? = try {
        prefs.getString(PREF_TOKEN, null)
    } catch (_: Exception) {
        null
    }
}

internal interface DevModeHandler {
    fun eval(code: String): Pair<Boolean, String>
    fun dump(): Triple<Boolean, Int, String>
    fun pushModule(fileName: String, bytes: ByteArray): ModuleInstallResult
    fun onModuleInstalled(moduleId: String)
    fun reload(moduleId: String?)
    fun toggle(moduleId: String, enabled: Boolean): Boolean
    fun logs(clear: Boolean): Pair<Int, String>
    fun execGlobalAction(actionId: Int): Boolean
    fun execNodeAction(ref: Int, actionId: Int, args: Map<String, Any?>?): Boolean
    fun execGesture(spec: GestureSpec): Boolean
}

/**
 * Optional loopback-only (`127.0.0.1`) newline-delimited JSON Dev Mode server.
 *
 * Security invariants:
 * - Strictly binds to `InetAddress.getLoopbackAddress()`, never `0.0.0.0`.
 * - Rejects non-loopback peers and requires a constant-time 256-bit bearer token on every command.
 * - Bounds line length and concurrent client count.
 * - Never logs tokens, Lua code, or request/response bodies.
 */
internal class DevModeServer(
    private val port: Int,
    private val tokenProvider: () -> String,
    private val handler: DevModeHandler
) : Closeable {

    companion object {
        const val MAX_LINE_BYTES = ModuleLimits.MAX_FILE_BYTES + 128 * 1024
        const val SOCKET_TIMEOUT_MS = 10_000
        const val MAX_CLIENTS = 4
        const val MAX_REQUESTS_PER_CLIENT = 100
    }

    private val lock = Any()
    private val clientPermits = Semaphore(MAX_CLIENTS)
    private val executor = ThreadPoolExecutor(
        2,
        MAX_CLIENTS + 1,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(16),
        backgroundThreadFactory("ReiDevMode")
    ).apply { allowCoreThreadTimeOut(true) }

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    val boundPort: Int
        get() = serverSocket?.localPort ?: port

    fun isRunning(): Boolean = running

    fun start(): Boolean = synchronized(lock) {
        if (running) return true
        return try {
            val socket = ServerSocket(port, 8, InetAddress.getLoopbackAddress())
            serverSocket = socket
            running = true
            executor.execute { acceptLoop(socket) }
            LogBuffer.log("DevMode", "started on 127.0.0.1:${socket.localPort}")
            true
        } catch (e: Exception) {
            LogBuffer.log("DevMode", "start failed (${e.javaClass.simpleName})")
            running = false
            serverSocket = null
            false
        }
    }

    override fun close() {
        val socket: ServerSocket?
        synchronized(lock) {
            running = false
            socket = serverSocket
            serverSocket = null
        }
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        executor.shutdownNow()
        LogBuffer.log("DevMode", "stopped")
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running && !socket.isClosed) {
            val client: Socket = try {
                socket.accept()
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                if (!running) break
                continue
            }
            val addr = client.inetAddress
            if (addr == null || !addr.isLoopbackAddress || !clientPermits.tryAcquire()) {
                try {
                    client.close()
                } catch (_: Exception) {
                }
                continue
            }
            executor.execute {
                try {
                    handleClient(client)
                } finally {
                    clientPermits.release()
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(s.getInputStream(), 8 * 1024)
                val output = s.getOutputStream()
                var requests = 0
                while (running && requests < MAX_REQUESTS_PER_CLIENT) {
                    val line = JsonLineIo.readBoundedLine(input, MAX_LINE_BYTES) ?: break
                    if (line.isBlank()) continue
                    requests++
                    val (response, closeAfter) = processLine(line)
                    JsonLineIo.writeJsonLine(output, s, response.toString())
                    if (closeAfter) break
                }
            } catch (_: Exception) {
                // Client disconnected or timed out.
            }
        }
    }

    internal fun processLine(line: String): Pair<JSONObject, Boolean> {
        val req = try {
            JSONObject(line)
        } catch (_: Exception) {
            return errorJson("invalid_json") to true
        }
        val expectedToken = tokenProvider()
        val providedToken = req.optString("token", "")
        if (!DevModeConfig.constantTimeEquals(expectedToken, providedToken)) {
            LogBuffer.log("DevMode", "unauthorized request rejected")
            return errorJson("unauthorized") to true
        }

        val cmd = req.optString("cmd", "").trim().lowercase()
        return try {
            val res = when (cmd) {
                "eval" -> {
                    if (!req.has("code") || req.isNull("code")) {
                        errorJson("missing_code")
                    } else {
                        val (ok, out) = handler.eval(req.getString("code"))
                        JSONObject().put("ok", ok).put(if (ok) "result" else "error", out)
                    }
                }
                "dump" -> {
                    val (ok, count, dump) = handler.dump()
                    if (ok) {
                        JSONObject().put("ok", true).put("count", count).put("dump", dump)
                    } else {
                        errorJson("dump_failed")
                    }
                }
                "push_module" -> handlePushModule(req)
                "reload" -> {
                    val id = req.optString("id", "").takeIf { it.isNotBlank() }
                    if (id != null && !ModuleLimits.isValidModuleId(id)) {
                        errorJson("invalid_module_id")
                    } else {
                        handler.reload(id)
                        JSONObject().put("ok", true)
                    }
                }
                "toggle" -> {
                    val id = req.optString("id", "").trim()
                    if (!ModuleLimits.isValidModuleId(id) || !req.has("enabled")) {
                        errorJson("invalid_args")
                    } else {
                        val ok = handler.toggle(id, req.optBoolean("enabled", false))
                        JSONObject().put("ok", ok)
                    }
                }
                "logs" -> {
                    val clear = req.optBoolean("clear", false)
                    val (count, text) = handler.logs(clear)
                    JSONObject().put("ok", true).put("lines", count).put("logs", text)
                }
                "exec_action" -> handleExecAction(req)
                else -> errorJson("unknown_cmd")
            }
            res to false
        } catch (e: Exception) {
            LogBuffer.log("DevMode", "cmd=$cmd error=${e.javaClass.simpleName}")
            errorJson("internal_error") to false
        }
    }

    private fun handlePushModule(req: JSONObject): JSONObject {
        val name = req.optString("name", "plugin.py").trim().ifEmpty { "plugin.py" }
        val bytes: ByteArray = when {
            req.has("base64") && !req.isNull("base64") -> {
                try {
                    Base64.decode(req.getString("base64"), Base64.DEFAULT)
                } catch (_: Exception) {
                    return errorJson("invalid_base64")
                }
            }
            req.has("content") && !req.isNull("content") -> {
                req.getString("content").toByteArray(Charsets.UTF_8)
            }
            else -> return errorJson("missing_content")
        }
        return when (val result = handler.pushModule(name, bytes)) {
            is ModuleInstallResult.Success -> {
                handler.onModuleInstalled(result.config.id)
                JSONObject().put("ok", true).put("id", result.config.id)
            }
            is ModuleInstallResult.Error -> errorJson(result.message)
        }
    }

    private fun handleExecAction(req: JSONObject): JSONObject {
        return when (req.optString("type", "").trim().lowercase()) {
            "global" -> {
                if (!req.has("action_id")) return errorJson("missing_action_id")
                val ok = handler.execGlobalAction(req.getInt("action_id"))
                JSONObject().put("ok", ok)
            }
            "node" -> {
                if (!req.has("ref") || !req.has("action_id")) return errorJson("missing_args")
                val argsMap = parseActionArgsObject(req.optJSONObject("args"))
                val ok = handler.execNodeAction(req.getInt("ref"), req.getInt("action_id"), argsMap)
                JSONObject().put("ok", ok)
            }
            "gesture" -> {
                val spec = parseGestureStrokes(req.optJSONArray("strokes"), req.optLong("duration_ms", 100L))
                    ?: return errorJson("invalid_gesture")
                val ok = handler.execGesture(spec)
                JSONObject().put("ok", ok)
            }
            else -> errorJson("unknown_action_type")
        }
    }

    private fun errorJson(message: String): JSONObject =
        JSONObject().put("ok", false).put("error", message)
}
