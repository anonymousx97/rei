package com.anonymousx97.rei.service

import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class LeaseWatchdogTest {

    @Test
    fun pingRefreshesAndMissingPingsExpire() {
        var nowMs = 1_000L
        val expired = mutableListOf<Pair<String, String>>()
        val looper = Looper.getMainLooper()
        val watchdog = LeaseWatchdog(
            handler = Handler(looper),
            timeoutMs = 4_000L,
            checkIntervalMs = 1_000L,
            clockMs = { nowMs },
            onExpired = { kind, key -> expired.add(kind to key) }
        )

        watchdog.ping("display", "s1")
        assertEquals(1, watchdog.size())

        // Refresh before timeout keeps lease alive.
        nowMs = 3_000L
        watchdog.ping("display", "s1")
        shadowOf(looper).idleFor(1_000L, TimeUnit.MILLISECONDS)
        assertEquals(emptyList<Pair<String, String>>(), expired)

        // Advance past timeout without pinging -> expires cleanly.
        nowMs = 7_100L
        shadowOf(looper).idleFor(1_000L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("display" to "s1"), expired)
        assertEquals(0, watchdog.size())
    }

    @Test
    fun releaseStopsExpiry() {
        var nowMs = 0L
        val expired = mutableListOf<Pair<String, String>>()
        val looper = Looper.getMainLooper()
        val watchdog = LeaseWatchdog(
            handler = Handler(looper),
            timeoutMs = 4_000L,
            checkIntervalMs = 1_000L,
            clockMs = { nowMs },
            onExpired = { kind, key -> expired.add(kind to key) }
        )

        watchdog.ping("overlay", "o1")
        watchdog.release("overlay", "o1")
        nowMs = 10_000L
        shadowOf(looper).idleFor(2_000L, TimeUnit.MILLISECONDS)
        assertEquals(emptyList<Pair<String, String>>(), expired)
        assertEquals(0, watchdog.size())
    }
}
