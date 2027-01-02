package com.anonymousx97.rei.manager

import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale

/**
 * Process-local RAM ring buffer for diagnostic metadata (never user text,
 * transcripts, keys, screenshots, or tokens).
 *
 * Always captures verbose diagnostics and full exception traces in RAM so the Console
 * can toggle Verbose on/off retroactively without reproducing a failure.
 */
object LogBuffer {
    const val PREF_VERBOSE = "log_verbose"
    const val MAX_LINES = 500
    const val MAX_VERBOSE_LINES = 2_000

    private data class LogEntry(val text: String, val verbose: Boolean)

    private val lock = Any()
    private val entries = ArrayDeque<LogEntry>(MAX_LINES + 128)
    private val timestampFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var normalCount = 0
    private var verboseCount = 0
    private var totalChars = 0L
    private var mutationVersion = 0L

    fun log(tag: String, message: String) {
        synchronized(lock) {
            appendLocked("${timestampFormat.format(Date())} [$tag] $message", verbose = false)
        }
    }

    fun logVerbose(tag: String, message: String) {
        synchronized(lock) {
            appendLocked("${timestampFormat.format(Date())} [$tag] $message", verbose = true)
        }
    }

    fun logTrace(tag: String, trace: String) {
        if (trace.isBlank()) return
        val lines = trace.trimEnd('\r', '\n').split('\n')
        synchronized(lock) {
            appendLocked("${timestampFormat.format(Date())} [$tag] --- trace ---", verbose = true)
            for (line in lines) {
                appendLocked(line.trimEnd('\r'), verbose = true)
            }
        }
    }

    fun logError(tag: String, message: String, error: Throwable) {
        synchronized(lock) {
            val header = "${timestampFormat.format(Date())} [$tag] ERROR $message: ${error.javaClass.name}: ${error.message.orEmpty()}"
            appendLocked(header, verbose = false)
            val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
            var current: Throwable? = error
            var first = true
            while (current != null && seen.add(current)) {
                if (!first) {
                    appendLocked("  Caused by: ${current.javaClass.name}: ${current.message.orEmpty()}", verbose = true)
                }
                for (frame in current.stackTrace) {
                    appendLocked("    at $frame", verbose = true)
                }
                current = current.cause
                first = false
            }
        }
    }

    fun dump(includeVerbose: Boolean = true): String = synchronized(lock) {
        if (includeVerbose) {
            entries.joinToString("\n") { it.text }
        } else {
            entries.asSequence().filter { !it.verbose }.joinToString("\n") { it.text }
        }
    }

    fun size(includeVerbose: Boolean = true): Int = synchronized(lock) {
        if (includeVerbose) entries.size else normalCount
    }

    fun estimatedBytes(): Long = synchronized(lock) {
        totalChars * 2L
    }

    fun version(): Long = synchronized(lock) {
        mutationVersion
    }

    fun clear() = synchronized(lock) {
        entries.clear()
        normalCount = 0
        verboseCount = 0
        totalChars = 0L
        mutationVersion++
    }

    private fun appendLocked(line: String, verbose: Boolean) {
        if (verbose) {
            if (verboseCount >= MAX_VERBOSE_LINES) evictOldestLocked(targetVerbose = true)
            verboseCount++
        } else {
            if (normalCount >= MAX_LINES) evictOldestLocked(targetVerbose = false)
            normalCount++
        }
        entries.addLast(LogEntry(line, verbose))
        totalChars += line.length
        mutationVersion++
    }

    private fun evictOldestLocked(targetVerbose: Boolean) {
        val iter = entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (entry.verbose == targetVerbose) {
                iter.remove()
                totalChars = (totalChars - entry.text.length).coerceAtLeast(0L)
                if (targetVerbose) verboseCount-- else normalCount--
                return
            }
        }
    }
}
