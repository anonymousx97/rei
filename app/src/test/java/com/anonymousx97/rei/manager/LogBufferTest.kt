package com.anonymousx97.rei.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LogBufferTest {

    @Before
    fun setUp() {
        LogBuffer.clear()
    }

    @Test
    fun capsBufferAtMaxLinesDroppingOldest() {
        for (i in 1..(LogBuffer.MAX_LINES + 25)) {
            LogBuffer.log("Test", "line-$i")
        }
        assertEquals(LogBuffer.MAX_LINES, LogBuffer.size())
        val dumped = LogBuffer.dump()
        assertFalse(dumped.contains("line-1\n"))
        assertTrue(dumped.contains("line-26"))
        assertTrue(dumped.contains("line-${LogBuffer.MAX_LINES + 25}"))
    }

    @Test
    fun logErrorCapturesClassMessageAndStack() {
        val cause = IllegalStateException("root cause")
        val error = RuntimeException("outer failure", cause)
        LogBuffer.logError("Lua", "init failed", error)

        val dumped = LogBuffer.dump()
        assertTrue(dumped.contains("ERROR init failed: java.lang.RuntimeException: outer failure"))
        assertTrue(dumped.contains("at "))
        assertTrue(dumped.contains("Caused by: java.lang.IllegalStateException: root cause"))
    }

    @Test
    fun verboseAndTraceLinesAreAlwaysCapturedAndFilteredByFlag() {
        LogBuffer.log("Modules", "summary")
        LogBuffer.logVerbose("Modules", "builtins [bundled]: copy.py")
        LogBuffer.logTrace("Modules", "Traceback (most recent call last):\n  File \"a.py\", line 1\nAttributeError: x")

        val normal = LogBuffer.dump(includeVerbose = false)
        assertTrue(normal.contains("summary"))
        assertFalse(normal.contains("copy.py"))
        assertFalse(normal.contains("Traceback"))

        val verbose = LogBuffer.dump(includeVerbose = true)
        assertTrue(verbose.contains("summary"))
        assertTrue(verbose.contains("builtins [bundled]: copy.py"))
        assertTrue(verbose.contains("Traceback (most recent call last):"))
        assertTrue(verbose.contains("AttributeError: x"))
    }

    @Test
    fun logErrorKeepsFullStackTraceInVerboseAndHeaderInNormal() {
        val cause = IllegalStateException("root cause")
        val error = RuntimeException("outer failure", cause)
        LogBuffer.logError("Python", "init failed", error)

        val normal = LogBuffer.dump(includeVerbose = false)
        assertTrue(normal.contains("ERROR init failed: java.lang.RuntimeException: outer failure"))
        assertFalse(normal.contains("    at "))

        val verbose = LogBuffer.dump(includeVerbose = true)
        assertTrue(verbose.contains("at "))
        assertTrue(verbose.contains("Caused by: java.lang.IllegalStateException: root cause"))
    }

    @Test
    fun clearEmptiesBuffer() {
        LogBuffer.log("Test", "hello")
        assertEquals(1, LogBuffer.size())
        LogBuffer.clear()
        assertEquals(0, LogBuffer.size())
        assertEquals("", LogBuffer.dump())
    }
}
