package com.anonymousx97.rei.service

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.WindowManager

internal enum class OverlayVAlign { TOP, CENTER, BOTTOM }
internal enum class OverlayHAlign { START, CENTER, END }

internal data class OverlayPlacement(
    val vAlign: OverlayVAlign = OverlayVAlign.TOP,
    val hAlign: OverlayHAlign = OverlayHAlign.CENTER,
    val offsetXDp: Int = 0,
    val offsetYDp: Int = 0
) {
    companion object {
        val TOP_CENTER = OverlayPlacement(OverlayVAlign.TOP, OverlayHAlign.CENTER)
        val BOTTOM_CENTER = OverlayPlacement(OverlayVAlign.BOTTOM, OverlayHAlign.CENTER)
    }
}

internal data class TargetWindowState(
    val bounds: SnapshotBounds?,
    val visible: Boolean,
    val focused: Boolean,
    val covered: Boolean,
    val isFloating: Boolean
)

/**
 * Shared overlay window-type, permission, pane-bounds, and occlusion helpers reused by
 * [PromptOverlay], [FloatingPillOverlay], [OverlayToast], and [ContextOverlay].
 */
internal object OverlayWindowSupport {

    fun canDrawOverlays(context: Context): Boolean = try {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    } catch (_: Exception) {
        false
    }

    /**
     * Window type for non-interactive visuals (`FloatingPillOverlay`, `OverlayToast`,
     * `ContextOverlay`). Returns `TYPE_APPLICATION_OVERLAY` when granted on API 26+, or `null`
     * so callers fall back to system `Toast` rather than drawing over QS/status bar.
     */
    fun resolveNonInteractiveWindowType(context: Context): Int? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && canDrawOverlays(context)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            null
        }

    /**
     * Window type for interactive confirmation prompts ([PromptOverlay]). Prefers
     * `TYPE_APPLICATION_OVERLAY` when granted (stays beneath QS/shade), falling back to
     * `TYPE_ACCESSIBILITY_OVERLAY` only when both IME and overlay permission are unavailable.
     */
    fun resolvePromptWindowType(context: Context): Int =
        resolveNonInteractiveWindowType(context)
            ?: WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    /**
     * Computes target pane bounds matching confirmation-dialog horizontal pane selection while
     * preserving the full host window's vertical span so top/bottom/scrim overlays aren't trapped
     * inside a short composer row.
     */
    fun computePaneBounds(
        anchor: PromptStyle.PromptAnchor?,
        screenW: Int,
        screenH: Int
    ): SnapshotBounds {
        val safeW = screenW.coerceAtLeast(1)
        val safeH = screenH.coerceAtLeast(1)
        val win = anchor?.window?.takeIf { it.right > it.left && it.bottom > it.top }
        val input = anchor?.input?.takeIf { it.right > it.left && it.bottom > it.top }
        val horizSource = PromptStyle.pickDockedTargetBounds(input, win, safeW)
        val rawLeft = (horizSource?.left ?: 0).coerceIn(0, safeW - 1)
        val rawRight = (horizSource?.right ?: safeW).coerceIn(rawLeft + 1, safeW)
        val snapped = PromptStyle.snapSpanIfNearFullWidth(
            PromptStyle.AnchorSpan(left = rawLeft, width = rawRight - rawLeft),
            safeW
        )
        val left = snapped.left.coerceIn(0, safeW - 1)
        val right = (left + snapped.width).coerceIn(left + 1, safeW)
        val top = (win?.top ?: 0).coerceIn(0, safeH - 1)
        val bottom = (win?.bottom ?: safeH).coerceIn(top + 1, safeH)
        return SnapshotBounds(left = left, top = top, right = right, bottom = bottom)
    }

    /**
     * Computes screen-space `(x, y)` inside [pane] clamped to `[safeTopPx, safeBottomPx]` for
     * `Gravity.TOP or Gravity.LEFT` windows.
     */
    fun computeOverlayPosition(
        pane: SnapshotBounds,
        contentW: Int,
        contentH: Int,
        safeTopPx: Int,
        safeBottomPx: Int,
        offsetXPx: Int,
        offsetYPx: Int,
        placement: OverlayPlacement
    ): Pair<Int, Int> {
        val paneW = (pane.right - pane.left).coerceAtLeast(1)
        val safeW = contentW.coerceIn(1, paneW)
        val maxX = (pane.right - safeW).coerceAtLeast(pane.left)
        val baseX = when (placement.hAlign) {
            OverlayHAlign.START -> pane.left
            OverlayHAlign.CENTER -> pane.left + (paneW - safeW) / 2
            OverlayHAlign.END -> pane.right - safeW
        }
        val x = (baseX + offsetXPx).coerceIn(pane.left, maxX)

        val effTop = maxOf(pane.top, safeTopPx)
        val effBottom = minOf(pane.bottom, safeBottomPx).coerceAtLeast(effTop + 1)
        val effH = (effBottom - effTop).coerceAtLeast(1)
        val maxY = (effBottom - contentH).coerceAtLeast(effTop)
        val baseY = when (placement.vAlign) {
            OverlayVAlign.TOP -> effTop
            OverlayVAlign.CENTER -> effTop + (effH - contentH) / 2
            OverlayVAlign.BOTTOM -> effBottom - contentH
        }
        val y = (baseY + offsetYPx).coerceIn(effTop, maxY)
        return x to y
    }

    /**
     * Returns `true` if the union of overlap from [higherRects] (or any single higher-layer app
     * window) covers at least [threshold] of [target]'s area. Pure helper for unit tests.
     */
    fun isWindowCoveredByHigherApp(
        target: SnapshotBounds,
        higherRects: List<SnapshotBounds>,
        threshold: Float = 0.8f
    ): Boolean {
        val tW = (target.right - target.left).toLong()
        val tH = (target.bottom - target.top).toLong()
        val tArea = tW * tH
        if (tArea <= 0L) return true
        for (h in higherRects) {
            val ox = (minOf(target.right, h.right) - maxOf(target.left, h.left)).coerceAtLeast(0).toLong()
            val oy = (minOf(target.bottom, h.bottom) - maxOf(target.top, h.top)).coerceAtLeast(0).toLong()
            if (ox * oy >= tArea * threshold) return true
        }
        return false
    }
}
