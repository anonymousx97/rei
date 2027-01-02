package com.anonymousx97.rei.py

import android.net.LocalSocket
import com.anonymousx97.rei.backgroundThreadFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Full-duplex multiplexed newline-delimited JSON RPC channel over an abstract Unix [LocalSocket].
 *
 * The reader thread never blocks on handler execution: incoming requests run on a coroutine
 * scope (`Dispatchers.IO`) and incoming responses complete pending futures, so arbitrarily
 * nested re-entrant calls (`p1 -> p2 -> p1 -> p2 -> p1`) cannot deadlock or hit a thread cap.
 */
internal class PyRpcChannel(
    private val socket: LocalSocket,
    private val threadPrefix: String,
    private val onRequestSuspend: suspend (method: String, args: JSONArray) -> Any?,
    private val onClosed: () -> Unit = {}
) : Closeable {

    companion object {
        const val MAX_FRAME_BYTES = 16 * 1024 * 1024
        const val DEFAULT_TIMEOUT_MS = 120_000L

        fun toJsonValue(value: Any?): Any = when (value) {
            null -> JSONObject.NULL
            is Boolean, is Int, is Long, is Double, is Float, is String, is JSONObject, is JSONArray -> value
            else -> value.toString()
        }

        fun optStringOrNull(arr: JSONArray, idx: Int): String? =
            if (idx >= arr.length() || arr.isNull(idx)) null else arr.optString(idx, "")

        fun optString(arr: JSONArray, idx: Int, def: String = ""): String =
            optStringOrNull(arr, idx) ?: def

        fun optInt(arr: JSONArray, idx: Int, def: Int = 0): Int =
            if (idx >= arr.length() || arr.isNull(idx)) def else arr.optInt(idx, def)

        fun optLong(arr: JSONArray, idx: Int, def: Long = 0L): Long =
            if (idx >= arr.length() || arr.isNull(idx)) def else arr.optLong(idx, def)

        fun optDouble(arr: JSONArray, idx: Int, def: Double = 0.0): Double =
            if (idx >= arr.length() || arr.isNull(idx)) def else arr.optDouble(idx, def)

        fun optBool(arr: JSONArray, idx: Int, def: Boolean = false): Boolean =
            if (idx >= arr.length() || arr.isNull(idx)) def else arr.optBoolean(idx, def)
    }

    private val input = BufferedInputStream(socket.inputStream, 16 * 1024)
    private val output = socket.outputStream
    private val writeLock = Any()
    private val nextId = AtomicLong(1L)
    private val closed = AtomicBoolean(false)
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JSONObject>>()
    private val rpcScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val readerThread = backgroundThreadFactory("${threadPrefix}Read").newThread {
        readLoop()
    }

    fun start() {
        readerThread.start()
    }

    fun isClosed(): Boolean = closed.get()

    fun call(method: String, args: JSONArray = JSONArray(), timeoutMs: Long = DEFAULT_TIMEOUT_MS): JSONObject {
        if (closed.get()) return errorResponse("worker_died")
        val id = nextId.getAndIncrement()
        val future = CompletableFuture<JSONObject>()
        pending[id] = future
        val frame = buildRequestFrame(id, method, args)
        try {
            JsonLineIo.writeJsonLine(output, writeLock, frame)
        } catch (e: Throwable) {
            pending.remove(id)
            closeWithError("worker_died")
            return errorResponse("worker_died")
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            pending.remove(id)
            errorResponse("rpc_timeout")
        } catch (_: InterruptedException) {
            pending.remove(id)
            Thread.currentThread().interrupt()
            errorResponse("paused")
        } catch (_: Throwable) {
            pending.remove(id)
            errorResponse("worker_died")
        }
    }

    suspend fun callSuspend(
        method: String,
        args: JSONArray = JSONArray(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): JSONObject {
        if (closed.get()) return errorResponse("worker_died")
        val id = nextId.getAndIncrement()
        val frame = buildRequestFrame(id, method, args)
        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<JSONObject> { cont ->
                val future = CompletableFuture<JSONObject>()
                pending[id] = future
                future.whenComplete { res, _ ->
                    if (cont.isActive) cont.resume(res ?: errorResponse("worker_died"))
                }
                cont.invokeOnCancellation {
                    pending.remove(id)
                    future.cancel(false)
                }
                try {
                    JsonLineIo.writeJsonLine(output, writeLock, frame)
                } catch (_: Throwable) {
                    pending.remove(id)
                    closeWithError("worker_died")
                    if (cont.isActive) cont.resume(errorResponse("worker_died"))
                }
            }
        }
        if (result == null) {
            pending.remove(id)
            return errorResponse("rpc_timeout")
        }
        return result
    }

    fun callNoWait(method: String, args: JSONArray = JSONArray()) {
        if (closed.get()) return
        val frame = buildRequestFrame(0L, method, args)
        try {
            JsonLineIo.writeJsonLine(output, writeLock, frame)
        } catch (_: Throwable) {
            closeWithError("worker_died")
        }
    }

    private fun buildRequestFrame(id: Long, method: String, args: JSONArray): String =
        JSONObject()
            .put("t", "req")
            .put("id", id)
            .put("m", method)
            .put("a", args)
            .toString()

    fun failAllPending(errorCode: String) {
        val err = errorResponse(errorCode)
        val keys = ArrayList(pending.keys)
        for (id in keys) {
            pending.remove(id)?.complete(err)
        }
    }

    override fun close() {
        closeWithError("worker_died")
    }

    private fun closeWithError(errorCode: String) {
        if (!closed.compareAndSet(false, true)) return
        failAllPending(errorCode)
        try {
            socket.close()
        } catch (_: Throwable) {
        }
        rpcScope.cancel()
        try {
            onClosed()
        } catch (_: Throwable) {
        }
    }

    private fun readLoop() {
        try {
            while (!closed.get()) {
                val line = JsonLineIo.readBoundedLine(input, MAX_FRAME_BYTES) ?: break
                if (line.isBlank()) continue
                val msg = try {
                    JSONObject(line)
                } catch (_: Throwable) {
                    continue
                }
                when (msg.optString("t")) {
                    "res" -> {
                        val id = msg.optLong("id", -1L)
                        pending.remove(id)?.complete(msg)
                    }
                    "req" -> {
                        val id = msg.optLong("id", 0L)
                        val method = msg.optString("m", "")
                        val args = msg.optJSONArray("a") ?: JSONArray()
                        dispatchIncoming(id, method, args)
                    }
                }
            }
        } catch (_: Throwable) {
            // Socket closed or worker killed.
        } finally {
            closeWithError("worker_died")
        }
    }

    private fun dispatchIncoming(id: Long, method: String, args: JSONArray) {
        rpcScope.launch {
            if (closed.get()) return@launch
            val response = try {
                okResponse(id, onRequestSuspend(method, args))
            } catch (ce: CancellationException) {
                if (id > 0L && !closed.get()) writeResponse(id, failResponse(id, "paused"))
                throw ce
            } catch (e: Throwable) {
                failResponse(id, e.message ?: e.javaClass.simpleName)
            }
            if (id > 0L && !closed.get()) writeResponse(id, response)
        }
    }

    private fun okResponse(id: Long, data: Any?): JSONObject =
        JSONObject()
            .put("t", "res")
            .put("id", id)
            .put("ok", true)
            .put("d", toJsonValue(data))

    private fun failResponse(id: Long, error: String): JSONObject =
        JSONObject()
            .put("t", "res")
            .put("id", id)
            .put("ok", false)
            .put("e", error)

    private fun writeResponse(id: Long, response: JSONObject) {
        if (id <= 0L || closed.get()) return
        try {
            JsonLineIo.writeJsonLine(output, writeLock, response.toString())
        } catch (_: Throwable) {
            closeWithError("worker_died")
        }
    }

    private fun errorResponse(code: String): JSONObject =
        JSONObject().put("t", "res").put("ok", false).put("e", code)
}
