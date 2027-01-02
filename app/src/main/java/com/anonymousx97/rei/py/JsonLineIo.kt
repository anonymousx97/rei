package com.anonymousx97.rei.py

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Shared bounded UTF-8 newline-delimited JSON framing helpers reused by both
 * [com.anonymousx97.rei.dev.DevModeServer] and [PyRpcChannel].
 */
internal object JsonLineIo {
    fun readBoundedLine(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                return out.toString(Charsets.UTF_8.name()).trimEnd('\r')
            }
            if (out.size() >= maxBytes) {
                return null
            }
            out.write(b)
        }
    }

    fun writeJsonLine(output: OutputStream, writeLock: Any, payload: String) {
        val bytes = (payload + "\n").toByteArray(Charsets.UTF_8)
        synchronized(writeLock) {
            output.write(bytes)
            output.flush()
        }
    }
}
