package com.anonymousx97.rei.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import android.widget.Toast
import com.anonymousx97.rei.ui.components.SlateToastTokens

internal fun Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density + 0.5f).toInt()

/**
 * Renders the app's custom in-overlay toast using `TYPE_APPLICATION_OVERLAY` (below QS/shade)
 * when `SYSTEM_ALERT_WINDOW` is granted on API 26+, falling back to system `Toast` otherwise.
 * All methods are main-thread safe.
 */
class OverlayToast(private val context: Context, private val handler: Handler) {

    private var currentOverlayToast: View? = null
    private var dismissRunnable: Runnable? = null
    private var enterAnimator: AnimatorSet? = null
    private val exitingToasts = ArrayList<Pair<View, AnimatorSet>>()
    @Volatile private var activePackage: String? = null

    private fun dp(value: Int): Int = context.dp(value)

    fun isActive(): Boolean = currentOverlayToast != null
    fun activeTargetPackage(): String? = activePackage

    /** Show [msg] optionally anchored inside [anchor]'s target pane, replacing any active toast. */
    @SuppressLint("RtlHardcoded")
    internal fun show(
        msg: String,
        anchor: PromptStyle.PromptAnchor? = null,
        placement: OverlayPlacement = OverlayPlacement.BOTTOM_CENTER
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { show(msg, anchor, placement) }
            return
        }
        dismiss()
        val windowType = OverlayWindowSupport.resolveNonInteractiveWindowType(context)
        if (windowType == null) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            return
        }
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: run {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            return
        }

        val dm = context.resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val pane = if (anchor != null) {
            OverlayWindowSupport.computePaneBounds(anchor, screenW, screenH)
        } else {
            SnapshotBounds(0, 0, screenW, screenH)
        }
        val paneW = (pane.right - pane.left).coerceAtLeast(1)

        val textView = TextView(context).apply {
            text = msg
            setTextColor(Color.WHITE)
            textSize = SlateToastTokens.TEXT_SIZE_SP.toFloat()
            setPadding(
                dp(SlateToastTokens.HORIZONTAL_PADDING_DP), dp(SlateToastTokens.VERTICAL_PADDING_DP),
                dp(SlateToastTokens.HORIZONTAL_PADDING_DP), dp(SlateToastTokens.VERTICAL_PADDING_DP)
            )
            maxWidth = (paneW * SlateToastTokens.MAX_WIDTH_FRACTION).toInt().coerceAtLeast(dp(80))
            background = GradientDrawable().apply {
                setColor(TOAST_BACKGROUND_COLOR)
                cornerRadius = dp(SlateToastTokens.CORNER_RADIUS_DP).toFloat()
            }
            gravity = Gravity.CENTER
            alpha = 0f
            translationY = dp(TOAST_SLIDE_DISTANCE_DP).toFloat()
        }

        val bottomMargin = dp(TOAST_BOTTOM_MARGIN_DP)
        val params = if (anchor != null) {
            textView.measure(
                View.MeasureSpec.makeMeasureSpec(paneW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST)
            )
            val safeBottom = if (anchor.isFloating) pane.bottom - dp(12) else pane.bottom - bottomMargin
            val (px, py) = OverlayWindowSupport.computeOverlayPosition(
                pane = pane,
                contentW = textView.measuredWidth,
                contentH = textView.measuredHeight,
                safeTopPx = pane.top + dp(12),
                safeBottomPx = safeBottom.coerceAtLeast(pane.top + 1),
                offsetXPx = dp(placement.offsetXDp),
                offsetYPx = dp(placement.offsetYDp),
                placement = placement
            )
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                x = px
                y = py
                windowAnimations = 0
            }
        } else {
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = bottomMargin
                windowAnimations = 0
            }
        }

        try {
            wm.addView(textView, params)
            currentOverlayToast = textView
            activePackage = anchor?.targetPackage

            AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(textView, View.ALPHA, 0f, 1f),
                    ObjectAnimator.ofFloat(textView, View.TRANSLATION_Y, dp(TOAST_SLIDE_DISTANCE_DP).toFloat(), 0f)
                )
                duration = TOAST_ANIM_DURATION_MS
                interpolator = DecelerateInterpolator()
                start()
                enterAnimator = this
            }

            val runnable = Runnable { dismissAnimated() }
            dismissRunnable = runnable
            handler.postDelayed(runnable, TOAST_DURATION_MS)
        } catch (_: Exception) {
            activePackage = null
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    /** Immediately remove any overlay toast (no exit animation). */
    fun dismiss() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { dismiss() }
            return
        }
        dismissRunnable?.let { handler.removeCallbacks(it) }
        dismissRunnable = null
        enterAnimator?.cancel()
        enterAnimator = null
        activePackage = null
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (exitingToasts.isNotEmpty()) {
            val copy = exitingToasts.toList()
            exitingToasts.clear()
            for ((view, anim) in copy) {
                try { anim.cancel() } catch (_: Exception) {}
                try {
                    view.visibility = View.GONE
                    wm?.removeView(view)
                } catch (_: Exception) {}
            }
        }
        currentOverlayToast?.let { view ->
            try {
                view.visibility = View.GONE
                wm?.removeView(view)
            } catch (_: Exception) {}
            currentOverlayToast = null
        }
    }

    private fun dismissAnimated() {
        dismissRunnable?.let { handler.removeCallbacks(it) }
        dismissRunnable = null
        enterAnimator?.cancel()
        enterAnimator = null
        activePackage = null
        currentOverlayToast?.let { view ->
            currentOverlayToast = null
            try {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                val anim = AnimatorSet()
                val entry = view to anim
                anim.playTogether(
                    ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 0f),
                    ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, view.translationY, dp(TOAST_SLIDE_DISTANCE_DP).toFloat())
                )
                anim.duration = TOAST_ANIM_DURATION_MS
                anim.interpolator = DecelerateInterpolator()
                anim.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (exitingToasts.remove(entry)) {
                            view.visibility = View.GONE
                            try { wm?.removeView(view) } catch (_: Exception) {}
                        }
                    }
                })
                exitingToasts.add(entry)
                anim.start()
            } catch (_: Exception) {
                try {
                    view.visibility = View.GONE
                    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                    wm?.removeView(view)
                } catch (_: Exception) {}
            }
        }
    }

    companion object {
        private const val TOAST_BACKGROUND_COLOR = SlateToastTokens.BACKGROUND_ARGB
        private const val TOAST_DURATION_MS = SlateToastTokens.DURATION_MS
        private const val TOAST_BOTTOM_MARGIN_DP = SlateToastTokens.BOTTOM_MARGIN_DP
        private const val TOAST_ANIM_DURATION_MS = SlateToastTokens.ANIM_DURATION_MS.toLong()
        private const val TOAST_SLIDE_DISTANCE_DP = SlateToastTokens.SLIDE_DISTANCE_DP
    }
}
