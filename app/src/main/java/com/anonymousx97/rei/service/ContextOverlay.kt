package com.anonymousx97.rei.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.anonymousx97.rei.ui.components.SlateToastTokens

/**
 * Displays a non-interactive dim scrim with spinner (`TYPE_APPLICATION_OVERLAY`, below QS/shade)
 * scoped to the target app/pane while locating reply context during deferred `Insert`/`Send`.
 *
 * Security and lifecycle invariants:
 * - Uses `TYPE_APPLICATION_OVERLAY` when `SYSTEM_ALERT_WINDOW` is granted on API 26+, falling
 *   back to a debounced system `Toast` otherwise (never draws over QS/status bar).
 * - Always sets `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE` so touches, focus, and gestures pass through.
 * - Enforces a hard [WATCHDOG_MS] auto-dismiss timer so the overlay can never get stuck on screen.
 */
class ContextOverlay(private val context: Context, private val handler: Handler) {

    // Mutated strictly on the main thread so post/dismiss ordering stays deterministic.
    private var currentOverlay: View? = null
    private var watchdogRunnable: Runnable? = null
    private var overlayToken: Long = 0L
    private var lastFallbackToastMs: Long = 0L
    @Volatile private var activePackage: String? = null

    private fun dp(value: Int): Int = context.dp(value)

    fun isActive(): Boolean = currentOverlay != null
    fun activeTargetPackage(): String? = activePackage

    /** Show pane-bounded dim scrim and spinner with [message]; replaces any existing overlay. */
    @SuppressLint("RtlHardcoded")
    internal fun show(message: String, anchor: PromptStyle.PromptAnchor? = null) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { show(message, anchor) }
            return
        }
        dismiss()
        val windowType = OverlayWindowSupport.resolveNonInteractiveWindowType(context)
        if (windowType == null) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFallbackToastMs >= FALLBACK_TOAST_DEBOUNCE_MS) {
                lastFallbackToastMs = now
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
            return
        }
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return

        val dm = context.resources.displayMetrics
        val pane = OverlayWindowSupport.computePaneBounds(anchor, dm.widthPixels, dm.heightPixels)
        val paneW = (pane.right - pane.left).coerceAtLeast(1)
        val paneH = (pane.bottom - pane.top).coerceAtLeast(1)

        val spinner = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
        }
        val label = TextView(context).apply {
            text = message
            setTextColor(Color.WHITE)
            textSize = SlateToastTokens.TEXT_SIZE_SP.toFloat()
            maxWidth = (paneW * SlateToastTokens.MAX_WIDTH_FRACTION).toInt().coerceAtLeast(dp(80))
        }
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(SlateToastTokens.HORIZONTAL_PADDING_DP),
                dp(SlateToastTokens.VERTICAL_PADDING_DP),
                dp(SlateToastTokens.HORIZONTAL_PADDING_DP),
                dp(SlateToastTokens.VERTICAL_PADDING_DP)
            )
            background = GradientDrawable().apply {
                setColor(SlateToastTokens.BACKGROUND_ARGB)
                cornerRadius = dp(SlateToastTokens.CORNER_RADIUS_DP).toFloat()
            }
            addView(spinner)
            addView(
                label,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(SPINNER_LABEL_GAP_DP)
                }
            )
        }
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(SCRIM_ARGB)
            addView(
                pill,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
        }

        val params = WindowManager.LayoutParams(
            paneW,
            paneH,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = pane.left
            y = pane.top
            windowAnimations = 0
        }

        try {
            wm.addView(scrim, params)
            currentOverlay = scrim
            activePackage = anchor?.targetPackage
            val token = ++overlayToken
            val watchdog = Runnable {
                if (token == overlayToken) {
                    dismiss()
                }
            }
            watchdogRunnable = watchdog
            handler.postDelayed(watchdog, WATCHDOG_MS)
        } catch (_: Exception) {
            currentOverlay = null
            activePackage = null
        }
    }

    /** Immediately remove the overlay and cancel its watchdog. */
    fun dismiss() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { dismiss() }
            return
        }
        overlayToken++
        watchdogRunnable?.let { handler.removeCallbacks(it) }
        watchdogRunnable = null
        activePackage = null
        currentOverlay?.let { view ->
            try {
                view.visibility = View.GONE
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                wm?.removeView(view)
            } catch (_: Exception) {
            }
            currentOverlay = null
        }
    }

    companion object {
        const val WATCHDOG_MS = 4_000L
        private const val SCRIM_ARGB = 0x66000000
        private const val SPINNER_LABEL_GAP_DP = 12
        private const val FALLBACK_TOAST_DEBOUNCE_MS = 2_000L
    }
}
