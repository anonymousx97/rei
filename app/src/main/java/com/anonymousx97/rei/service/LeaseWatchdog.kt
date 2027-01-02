package com.anonymousx97.rei.service

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Lightweight lease watchdog for long-running helper ops (`ctx.display()`, non-persistent
 * `ctx.overlay.draw()`). Schedules a single check on [handler] only while entries exist
 * (0% CPU when idle).
 */
internal class LeaseWatchdog(
    private val handler: Handler,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val checkIntervalMs: Long = DEFAULT_CHECK_INTERVAL_MS,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val onExpired: (kind: String, key: String) -> Unit
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, Triple<String, String, Long>>()
    private var scheduled = false

    private val checkRunnable = object : Runnable {
        override fun run() {
            val expired: List<Pair<String, String>>
            val keepRunning: Boolean
            synchronized(lock) {
                scheduled = false
                if (entries.isEmpty()) return
                val now = clockMs()
                val out = ArrayList<Pair<String, String>>()
                val iter = entries.entries.iterator()
                while (iter.hasNext()) {
                    val (_, triple) = iter.next()
                    if (now - triple.third > timeoutMs) {
                        out.add(triple.first to triple.second)
                        iter.remove()
                    }
                }
                expired = out
                keepRunning = entries.isNotEmpty()
                if (keepRunning) {
                    scheduled = true
                    handler.postDelayed(this, checkIntervalMs)
                }
            }
            for ((kind, key) in expired) {
                onExpired(kind, key)
            }
        }
    }

    fun ping(kind: String, key: String) {
        if (kind.isBlank() || key.isBlank()) return
        val id = "$kind:$key"
        val needSchedule: Boolean
        synchronized(lock) {
            entries[id] = Triple(kind, key, clockMs())
            needSchedule = !scheduled
            if (needSchedule) scheduled = true
        }
        if (needSchedule) {
            handler.postDelayed(checkRunnable, checkIntervalMs)
        }
    }

    fun release(kind: String, key: String) {
        val id = "$kind:$key"
        val cancel: Boolean
        synchronized(lock) {
            entries.remove(id)
            cancel = entries.isEmpty() && scheduled
            if (cancel) scheduled = false
        }
        if (cancel) {
            handler.removeCallbacks(checkRunnable)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            entries.clear()
            scheduled = false
        }
        if (Looper.myLooper() == handler.looper) {
            handler.removeCallbacks(checkRunnable)
        } else {
            handler.post { handler.removeCallbacks(checkRunnable) }
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 4_000L
        const val DEFAULT_CHECK_INTERVAL_MS = 1_000L
    }
}
