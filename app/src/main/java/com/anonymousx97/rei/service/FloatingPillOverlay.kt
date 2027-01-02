package com.anonymousx97.rei.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.anonymousx97.rei.ui.components.SlateToastTokens

/**
 * Renders live, non-touchable `TYPE_APPLICATION_OVERLAY` status/progress pills driven by
 * `ctx.display()` (`await display.show()` / `await display.progress()` / `await display.hide()`).
 *
 * - Scoped to the target app/pane via [OverlayWindowSupport.computePaneBounds] (top-center by
 *   default, optional [OverlayPlacement]); hides cleanly when the target app disappears/is covered.
 * - Falls back to at most one system `Toast` per `ownerId` when `SYSTEM_ALERT_WINDOW` is missing.
 * - `N == 1`: 1 pill; `N == 2`: 2 stacked centered pills; `N > 2`: `1st` pill + smaller `(+N-1)`.
 * - No blind watchdog timer — cleared on `hide()`, command exit, worker disconnect, pause,
 *   screen off, `onInterrupt`, `onUnbind`, and `onDestroy`.
 */
internal class FloatingPillOverlay(private val context: Context, private val handler: Handler) {

    private data class DisplayItem(val text: String, val current: Double, val total: Double) {
        val hasProgress: Boolean get() = total.isFinite() && current.isFinite() && total > 0.0
    }

    private enum class SlotMode { SPINNER, PROGRESS, OVERFLOW }

    private class PillSlot(
        val mode: SlotMode,
        val view: LinearLayout,
        val labelView: TextView,
        val pctView: TextView? = null,
        val progressBar: ProgressBar? = null
    )

    // Mutated strictly on the main thread so queued post/remove calls execute FIFO.
    private var rootContainer: LinearLayout? = null
    private var rootParams: WindowManager.LayoutParams? = null
    private var slot1: PillSlot? = null
    private var slot2: PillSlot? = null
    private val activeItems = LinkedHashMap<String, DisplayItem>()
    private val toastedOwnerIds = HashSet<String>()
    @Volatile private var activeAnchor: PromptStyle.PromptAnchor? = null
    @Volatile private var activePlacement: OverlayPlacement = OverlayPlacement.TOP_CENTER
    @Volatile private var activePane: SnapshotBounds? = null
    @Volatile private var activePackage: String? = null
    private var hiddenByAppSwitch: Boolean = false

    fun isActive(): Boolean = activeItems.isNotEmpty()
    fun hasOwner(ownerId: String): Boolean = activeItems.containsKey(ownerId)
    fun activeTargetPackage(): String? = activePackage
    internal fun activePaneBounds(): SnapshotBounds? = activePane

    private fun dp(value: Int): Int = context.dp(value)

    private fun currentPaneBounds(): SnapshotBounds {
        val dm = context.resources.displayMetrics
        return activePane ?: OverlayWindowSupport.computePaneBounds(activeAnchor, dm.widthPixels, dm.heightPixels)
    }

    private fun maxPillWidthPx(): Int {
        val pane = currentPaneBounds()
        val paneW = (pane.right - pane.left).coerceAtLeast(dp(96))
        return minOf(paneW - dp(32), dp(MAX_PILL_WIDTH_DP)).coerceAtLeast(dp(80))
    }

    private fun formatText(raw: String): String =
        if (raw.length > MAX_TEXT_CHARS) raw.take(MAX_TEXT_CHARS - 3) + "..." else raw

    fun showDisplay(
        ownerId: String,
        text: String,
        current: Double = -1.0,
        total: Double = -1.0,
        anchor: PromptStyle.PromptAnchor? = null,
        placement: OverlayPlacement? = null
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showDisplay(ownerId, text, current, total, anchor, placement) }
            return
        }
        if (anchor != null) {
            val dm = context.resources.displayMetrics
            activeAnchor = anchor
            activePackage = anchor.targetPackage
            activePane = OverlayWindowSupport.computePaneBounds(anchor, dm.widthPixels, dm.heightPixels)
            hiddenByAppSwitch = false
        }
        if (placement != null) activePlacement = placement
        // Overwriting an existing key keeps original insertion order (1st then 2nd).
        activeItems[ownerId] = DisplayItem(text = formatText(text), current = current, total = total)
        render()
    }

    fun dismissDisplay(ownerId: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { dismissDisplay(ownerId) }
            return
        }
        toastedOwnerIds.remove(ownerId)
        if (activeItems.remove(ownerId) != null) {
            render()
        }
    }

    fun dismissAll() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { dismissAll() }
            return
        }
        activeItems.clear()
        toastedOwnerIds.clear()
        activeAnchor = null
        activePane = null
        activePackage = null
        activePlacement = OverlayPlacement.TOP_CENTER
        hiddenByAppSwitch = false
        removeRootView()
    }

    /** Hides/shows the pill window and updates pane position based on target window visibility. */
    fun applyTargetWindowState(state: TargetWindowState) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { applyTargetWindowState(state) }
            return
        }
        if (activeItems.isEmpty()) return
        hiddenByAppSwitch = !state.visible
        if (!state.visible) {
            rootContainer?.visibility = View.GONE
            return
        }
        state.bounds?.let { b ->
            val dm = context.resources.displayMetrics
            val prevAnchor = activeAnchor
            val nextAnchor = PromptStyle.PromptAnchor(
                input = prevAnchor?.input?.takeIf { !state.isFloating },
                window = b,
                isFloating = state.isFloating,
                targetPackage = activePackage
            )
            activeAnchor = nextAnchor
            activePane = OverlayWindowSupport.computePaneBounds(nextAnchor, dm.widthPixels, dm.heightPixels)
            val maxW = maxPillWidthPx()
            listOfNotNull(slot1, slot2).forEach { slot ->
                if (slot.mode == SlotMode.PROGRESS && slot.view.layoutParams.width != maxW) {
                    slot.view.layoutParams = slot.view.layoutParams.apply { width = maxW }
                }
            }
        }
        rootContainer?.visibility = View.VISIBLE
        repositionRoot()
    }

    private fun render() {
        val count = activeItems.size
        if (count == 0) {
            activeAnchor = null
            activePane = null
            activePackage = null
            hiddenByAppSwitch = false
            removeRootView()
            return
        }
        val windowType = OverlayWindowSupport.resolveNonInteractiveWindowType(context)
        if (windowType == null) {
            removeRootView()
            for ((id, item) in activeItems) {
                if (toastedOwnerIds.add(id)) {
                    Toast.makeText(context, item.text, Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        val root = ensureRootView(windowType) ?: return
        root.visibility = if (hiddenByAppSwitch) View.GONE else View.VISIBLE
        val iter = activeItems.values.iterator()
        val first = iter.next()
        val second = if (count == 2) iter.next() else null

        val s1Mode = if (first.hasProgress) SlotMode.PROGRESS else SlotMode.SPINNER
        val updatedSlot1 = bindSlot(slot1, s1Mode, first, overflowCount = 0, topMarginPx = 0)
        if (updatedSlot1 !== slot1) {
            slot1?.let { root.removeView(it.view) }
            root.addView(updatedSlot1.view, 0)
            slot1 = updatedSlot1
        }

        when {
            count == 1 -> {
                slot2?.let { root.removeView(it.view) }
                slot2 = null
            }
            count == 2 && second != null -> {
                val s2Mode = if (second.hasProgress) SlotMode.PROGRESS else SlotMode.SPINNER
                val updatedSlot2 = bindSlot(slot2, s2Mode, second, overflowCount = 0, topMarginPx = dp(PILL_GAP_DP))
                if (updatedSlot2 !== slot2) {
                    slot2?.let { root.removeView(it.view) }
                    root.addView(updatedSlot2.view)
                    slot2 = updatedSlot2
                }
            }
            else -> {
                val updatedSlot2 = bindSlot(slot2, SlotMode.OVERFLOW, null, overflowCount = count - 1, topMarginPx = dp(PILL_GAP_DP))
                if (updatedSlot2 !== slot2) {
                    slot2?.let { root.removeView(it.view) }
                    root.addView(updatedSlot2.view)
                    slot2 = updatedSlot2
                }
            }
        }
        repositionRoot()
    }

    private fun bindSlot(
        existing: PillSlot?,
        mode: SlotMode,
        item: DisplayItem?,
        overflowCount: Int,
        topMarginPx: Int
    ): PillSlot {
        val slot = if (existing != null && existing.mode == mode) {
            existing
        } else {
            buildSlot(mode, topMarginPx)
        }
        when (mode) {
            SlotMode.SPINNER -> slot.labelView.text = item?.text.orEmpty()
            SlotMode.PROGRESS -> {
                val data = item ?: return slot
                val frac = (data.current / data.total).coerceIn(0.0, 1.0)
                val pct = (frac * 100.0).toInt()
                slot.labelView.text = data.text
                slot.pctView?.text = "$pct%"
                slot.progressBar?.progress = (frac * PROGRESS_MAX).toInt()
            }
            SlotMode.OVERFLOW -> slot.labelView.text = "(+$overflowCount)"
        }
        return slot
    }

    private fun buildSlot(mode: SlotMode, topMarginPx: Int): PillSlot {
        val maxW = maxPillWidthPx()
        val lp = LinearLayout.LayoutParams(
            if (mode == SlotMode.PROGRESS) maxW else LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = topMarginPx
        }
        return when (mode) {
            SlotMode.SPINNER -> {
                val spinner = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
                    isIndeterminate = true
                    indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
                }
                val label = TextView(context).apply {
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    maxWidth = (maxW - dp(46)).coerceAtLeast(dp(60))
                }
                val pill = LinearLayout(context).apply {
                    layoutParams = lp
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    alpha = PILL_ALPHA
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                    background = pillBackground(dp(999).toFloat())
                    addView(spinner, LinearLayout.LayoutParams(dp(14), dp(14)))
                    addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(8)
                    })
                }
                PillSlot(mode, pill, label)
            }
            SlotMode.PROGRESS -> {
                val label = TextView(context).apply {
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val pct = TextView(context).apply {
                    setTextColor(0xCCFFFFFF.toInt())
                    textSize = 11f
                }
                val topRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(pct, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(8)
                    })
                }
                val track = GradientDrawable().apply {
                    setColor(0x40FFFFFF)
                    cornerRadius = dp(999).toFloat()
                }
                val fill = ClipDrawable(
                    GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = dp(999).toFloat()
                    },
                    Gravity.START,
                    ClipDrawable.HORIZONTAL
                )
                val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                    isIndeterminate = false
                    max = PROGRESS_MAX
                    progressDrawable = LayerDrawable(arrayOf(track, fill)).apply {
                        setId(0, android.R.id.background)
                        setId(1, android.R.id.progress)
                    }
                }
                val pill = LinearLayout(context).apply {
                    layoutParams = lp
                    orientation = LinearLayout.VERTICAL
                    alpha = PILL_ALPHA
                    setPadding(dp(12), dp(7), dp(12), dp(8))
                    background = pillBackground(dp(16).toFloat())
                    addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                    addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply {
                        topMargin = dp(6)
                    })
                }
                PillSlot(mode, pill, label, pct, bar)
            }
            SlotMode.OVERFLOW -> {
                val label = TextView(context).apply {
                    setTextColor(0xE6FFFFFF.toInt())
                    textSize = 11f
                }
                val pill = LinearLayout(context).apply {
                    layoutParams = lp
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    alpha = PILL_ALPHA
                    setPadding(dp(9), dp(4), dp(9), dp(4))
                    background = pillBackground(dp(999).toFloat())
                    addView(label)
                }
                PillSlot(mode, pill, label)
            }
        }
    }

    private fun pillBackground(radiusPx: Float) = GradientDrawable().apply {
        setColor(SlateToastTokens.BACKGROUND_ARGB)
        cornerRadius = radiusPx
    }

    @SuppressLint("RtlHardcoded")
    private fun ensureRootView(windowType: Int): LinearLayout? {
        rootContainer?.let { return it }
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
                if ((r - l) != (oldR - oldL) || (b - t) != (oldB - oldT)) {
                    repositionRoot()
                }
            }
        }
        val pane = currentPaneBounds()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = pane.left
            y = if (pane.top > 0) pane.top + dp(FLOATING_TOP_MARGIN_DP) else dp(FULLSCREEN_TOP_MARGIN_DP)
            windowAnimations = 0
        }
        return try {
            wm.addView(root, params)
            rootContainer = root
            rootParams = params
            root
        } catch (_: Exception) {
            null
        }
    }

    private fun repositionRoot() {
        val root = rootContainer ?: return
        val params = rootParams ?: return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val dm = context.resources.displayMetrics
        val pane = currentPaneBounds()
        val paneW = (pane.right - pane.left).coerceAtLeast(1)
        val contentW = root.width.takeIf { it > 0 } ?: run {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(paneW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST)
            )
            root.measuredWidth
        }
        val contentH = root.height.takeIf { it > 0 } ?: root.measuredHeight
        val isFloating = activeAnchor?.isFloating == true
        val safeTop = if (isFloating || pane.top > dp(24)) pane.top + dp(FLOATING_TOP_MARGIN_DP) else dp(FULLSCREEN_TOP_MARGIN_DP)
        val safeBottom = if (isFloating) pane.bottom - dp(12) else pane.bottom - dp(16)
        val (px, py) = OverlayWindowSupport.computeOverlayPosition(
            pane = pane,
            contentW = contentW,
            contentH = contentH,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom.coerceAtLeast(safeTop + 1),
            offsetXPx = dp(activePlacement.offsetXDp),
            offsetYPx = dp(activePlacement.offsetYDp),
            placement = activePlacement
        )
        if (params.x != px || params.y != py) {
            params.x = px
            params.y = py
            try {
                wm.updateViewLayout(root, params)
            } catch (_: Exception) {
            }
        }
    }

    private fun removeRootView() {
        rootContainer?.let { view ->
            try {
                view.visibility = View.GONE
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                wm?.removeView(view)
            } catch (_: Exception) {
            }
        }
        rootContainer = null
        rootParams = null
        slot1 = null
        slot2 = null
    }

    companion object {
        private const val MAX_TEXT_CHARS = 120
        private const val MAX_PILL_WIDTH_DP = 340
        private const val PILL_GAP_DP = 6
        private const val PILL_ALPHA = 0.90f
        private const val PROGRESS_MAX = 1000
        private const val FULLSCREEN_TOP_MARGIN_DP = 48
        private const val FLOATING_TOP_MARGIN_DP = 12
    }
}
