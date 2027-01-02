package com.anonymousx97.rei.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayWindowSupportTest {

    @Test
    fun computePaneBounds_matchesTwoPaneAndFloatingAndSinglePane() {
        // Two-pane tablet where host window is fullscreen [0..2560] and input is right pane [916..2541].
        val twoPane = OverlayWindowSupport.computePaneBounds(
            anchor = PromptStyle.PromptAnchor(
                input = SnapshotBounds(916, 1480, 2541, 1578),
                window = SnapshotBounds(0, 0, 2560, 1600),
                isFloating = false
            ),
            screenW = 2560,
            screenH = 1600
        )
        assertEquals(SnapshotBounds(916, 0, 2541, 1600), twoPane)

        // Dedicated narrower pane window takes priority over partial composer span.
        val dedicatedPane = OverlayWindowSupport.computePaneBounds(
            anchor = PromptStyle.PromptAnchor(
                input = SnapshotBounds(1100, 1480, 2400, 1578),
                window = SnapshotBounds(1024, 0, 2560, 1600),
                isFloating = false
            ),
            screenW = 2560,
            screenH = 1600
        )
        assertEquals(SnapshotBounds(1024, 0, 2560, 1600), dedicatedPane)

        // Floating window preserves both horizontal and vertical window bounds.
        val floating = OverlayWindowSupport.computePaneBounds(
            anchor = PromptStyle.PromptAnchor(
                input = SnapshotBounds(1659, 801, 2415, 899),
                window = SnapshotBounds(1643, 350, 2434, 908),
                isFloating = true
            ),
            screenW = 2560,
            screenH = 1600
        )
        assertEquals(SnapshotBounds(1643, 350, 2434, 908), floating)

        // Nearly full-width single-pane snaps flush to display edges.
        val singlePane = OverlayWindowSupport.computePaneBounds(
            anchor = PromptStyle.PromptAnchor(
                input = SnapshotBounds(16, 2100, 1064, 2220),
                window = SnapshotBounds(0, 0, 1080, 2400),
                isFloating = false
            ),
            screenW = 1080,
            screenH = 2400
        )
        assertEquals(SnapshotBounds(0, 0, 1080, 2400), singlePane)
    }

    @Test
    fun computeOverlayPosition_supportsTopCenterBottomAndClampsInsidePane() {
        val pane = SnapshotBounds(1000, 200, 2000, 1000)

        assertEquals(
            1350 to 240,
            OverlayWindowSupport.computeOverlayPosition(
                pane = pane, contentW = 300, contentH = 60,
                safeTopPx = 240, safeBottomPx = 980,
                offsetXPx = 0, offsetYPx = 0,
                placement = OverlayPlacement(OverlayVAlign.TOP, OverlayHAlign.CENTER)
            )
        )
        assertEquals(
            1000 to 580,
            OverlayWindowSupport.computeOverlayPosition(
                pane = pane, contentW = 300, contentH = 60,
                safeTopPx = 240, safeBottomPx = 980,
                offsetXPx = -50, offsetYPx = 0,
                placement = OverlayPlacement(OverlayVAlign.CENTER, OverlayHAlign.START)
            )
        )
        assertEquals(
            1700 to 920,
            OverlayWindowSupport.computeOverlayPosition(
                pane = pane, contentW = 300, contentH = 60,
                safeTopPx = 240, safeBottomPx = 980,
                offsetXPx = 20, offsetYPx = 40,
                placement = OverlayPlacement(OverlayVAlign.BOTTOM, OverlayHAlign.END)
            )
        )
    }

    @Test
    fun isWindowCoveredByHigherApp_detectsFullscreenOcclusionAndIgnoresSideBySide() {
        val target = SnapshotBounds(1200, 200, 2000, 1200)
        assertFalse(OverlayWindowSupport.isWindowCoveredByHigherApp(target, listOf(SnapshotBounds(0, 0, 1180, 1600))))
        assertFalse(OverlayWindowSupport.isWindowCoveredByHigherApp(target, listOf(SnapshotBounds(1800, 200, 2560, 1200))))
        assertTrue(OverlayWindowSupport.isWindowCoveredByHigherApp(target, listOf(SnapshotBounds(0, 0, 2560, 1600))))
        assertTrue(OverlayWindowSupport.isWindowCoveredByHigherApp(target, listOf(SnapshotBounds(1200, 200, 1950, 1150))))
    }
}
