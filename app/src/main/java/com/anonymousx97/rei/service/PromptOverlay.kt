package com.anonymousx97.rei.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import com.anonymousx97.rei.manager.CommandManager
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Fallback frosted prompt card (`TYPE_APPLICATION_OVERLAY` when granted on API 26+, else
 * `TYPE_ACCESSIBILITY_OVERLAY`) using the exact same monochrome SwiftSlate **Unified Box** and
 * top-down `Reject -> Insert -> Send` layout as [com.anonymousx97.rei.service.ime.Dialog] via
 * [PromptStyle] and [PromptCardBuilder].
 *
 * - Fits directly to the target input box bounds (`anchor.left .. anchor.right`, never centered).
 * - Uses API 31+ `FLAG_BLUR_BEHIND` + `blurBehindRadius` when available.
 * - Non-editable prompts stay `FLAG_NOT_FOCUSABLE`; editable prompts allow inline editing and
 *   return `{"choice":"<id>","text":"<edited>"}`.
 * - Enforces a hard timeout watchdog and never logs title, subtitle, body, or details text.
 */
class PromptOverlay(private val context: Context, private val handler: Handler) {

    @Volatile private var activeView: View? = null
    @Volatile private var activeLatch: CountDownLatch? = null
    @Volatile private var watchdogRunnable: Runnable? = null
    @Volatile private var dialogToken: Long = 0L
    @Volatile private var nextAnchor: PromptStyle.PromptAnchor? = null
    private val nextAnchorsByModule = java.util.concurrent.ConcurrentHashMap<String, PromptStyle.PromptAnchor>()
    @Volatile private var activePackage: String? = null
    @Volatile private var activeWindowBounds: SnapshotBounds? = null
    @Volatile private var shownAtMs: Long = 0L
    @Volatile private var reanchorRunnable: Runnable? = null
    @Volatile private var reanchorTrigger: (() -> Unit)? = null
    @Volatile private var reanchorCallback: ((String?, (PromptStyle.PromptAnchor?) -> Unit) -> Unit)? = null
    @Volatile private var windowStateApplier: ((TargetWindowState) -> Unit)? = null

    /** Supplies the screen-space input and host window bounds for the next [showDialog] call. */
    internal fun setNextAnchor(bounds: SnapshotBounds?) {
        nextAnchor = bounds?.let { PromptStyle.PromptAnchor(input = it, window = null, isFloating = false) }
    }

    internal fun setNextPromptAnchor(anchor: PromptStyle.PromptAnchor?, moduleId: String? = null) {
        if (!moduleId.isNullOrBlank()) {
            if (anchor == null) nextAnchorsByModule.remove(moduleId) else nextAnchorsByModule[moduleId] = anchor
        } else {
            nextAnchor = anchor
        }
    }

    internal fun peekNextPromptAnchor(moduleId: String? = null): PromptStyle.PromptAnchor? =
        if (!moduleId.isNullOrBlank()) nextAnchorsByModule[moduleId] ?: nextAnchor else nextAnchor

    /** Optional off-thread re-anchor hook called when the keyboard closes inside a floating window. */
    internal fun setReanchorCallback(cb: ((String?, (PromptStyle.PromptAnchor?) -> Unit) -> Unit)?) {
        reanchorCallback = cb
    }

    fun isActive(): Boolean = activeView != null
    fun isFloatingActive(): Boolean = activeWindowBounds != null
    fun activeTargetPackage(): String? = activePackage
    internal fun activeWindow(): SnapshotBounds? = activeWindowBounds

    /** Applies an off-thread target-window visibility/bounds snapshot without dropping unfocused floating windows. */
    internal fun applyTargetWindowState(state: TargetWindowState) {
        if (activeView == null) return
        handler.post { windowStateApplier?.invoke(state) }
    }

    /** Requests a debounced off-thread re-anchor (e.g. after soft keyboard closes). */
    fun requestReanchor() {
        reanchorTrigger?.invoke()
    }

    /** Lock-free check called from `TYPE_WINDOW_STATE_CHANGED` to dismiss on shade/app switches. */
    fun handleWindowPackageChange(eventPkg: String?, ownPkg: String, cachedImePkg: String?) {
        if (activeView == null) return
        val elapsed = SystemClock.elapsedRealtime() - shownAtMs
        if (PromptStyle.shouldDismissOverlayOnWindowChange(
                activePackage = activePackage,
                eventPackage = eventPkg,
                ownPackage = ownPkg,
                cachedImePackage = cachedImePkg,
                elapsedSinceShownMs = elapsed,
                graceMs = HIDE_GRACE_MS
            )
        ) {
            dismiss()
        }
    }

    private fun dp(value: Int): Int = context.dp(value)

    /**
     * Shows the floating prompt card specified by [specJson] and blocks the calling background
     * thread until a button is tapped, dismissed, paused, or timed out.
     */
    @SuppressLint("RtlHardcoded")
    fun showDialog(specJson: String, isPaused: () -> Boolean = { false }): String? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        if (isPaused()) return null

        val spec = PromptStyle.parseSpec(
            specJson = specJson,
            defaultTimeoutMs = DEFAULT_TIMEOUT_MS,
            minTimeoutMs = MIN_TIMEOUT_MS,
            maxTimeoutMs = MAX_TIMEOUT_MS,
            triggerPrefixes = CommandManager.peekCachedPrefixes()
        ) ?: return null

        val promptAnchor = nextAnchor
        nextAnchor = null
        var anchor = promptAnchor?.input
        var appWindow = promptAnchor?.window?.takeIf { promptAnchor.isFloating && it.right > it.left && it.bottom > it.top }
        val targetPkg = promptAnchor?.targetPackage
        val latch = CountDownLatch(1)
        val result = AtomicReference<String?>(null)
        val token = synchronized(this) { ++dialogToken }

        handler.post {
            if (token != dialogToken) {
                latch.countDown()
                return@post
            }
            dismissInternal()
            if (isPaused()) {
                latch.countDown()
                return@post
            }
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm == null) {
                latch.countDown()
                return@post
            }

            var editView: EditText? = null
            fun finish(choice: String?) {
                if (token != dialogToken) return
                val payload = when {
                    choice == null -> null
                    spec.editable -> JSONObject()
                        .put("choice", choice)
                        .put("text", (editView?.text?.toString() ?: spec.body).take(PromptStyle.MAX_BODY_CHARS))
                        .toString()
                    else -> choice
                }
                result.compareAndSet(null, payload)
                dismissInternal()
                latch.countDown()
            }

            val dm = context.resources.displayMetrics
            val initialOrientation = context.resources.configuration.orientation
            val initialScreenW = dm.widthPixels
            val initialScreenH = dm.heightPixels
            val gap = dp(ANCHOR_GAP_DP)
            var lastSafeTop = dp(SAFE_TOP_FALLBACK_DP)
            var lastNavBottom = 0
            var lastImeBottom = 0

            fun computeSpan(): PromptStyle.AnchorSpan {
                val win = appWindow
                val rLeft = win?.left ?: 0
                val rWidth = if (win != null) win.right - win.left else initialScreenW
                val localSpan = PromptStyle.computeAnchorSpan(
                    anchor = anchor,
                    windowLeftPx = rLeft,
                    windowWidthPx = rWidth,
                    sideMarginPx = dp(PromptStyle.SIDE_MARGIN_DP),
                    minWidthPx = dp(PromptStyle.MIN_CARD_WIDTH_DP),
                    fallbackMaxWidthPx = dp(PromptStyle.FALLBACK_MAX_WIDTH_DP)
                )
                return PromptStyle.AnchorSpan(left = rLeft + localSpan.left, width = localSpan.width)
            }
            var span = computeSpan()

            val cardScale = PromptStyle.computeVisualScale(span.width / dm.density.coerceAtLeast(0.5f))
            val stackButtons = spec.buttons.size >= 3 && span.width < dp(PromptStyle.MIN_CHIP_ROW_WIDTH_DP)
            val nonBodyChromePx = PromptCardBuilder.estimateChromeHeightPx(context, spec, stackButtons, cardScale)
            val defaultBodyCap = PromptCardBuilder.defaultBodyCapPx(context, cardScale)

            fun computeBodyCapPx(curAnchor: SnapshotBounds?, safeTopPx: Int, win: SnapshotBounds?): Int {
                val minBody = dp(PromptStyle.MIN_BODY_HEIGHT_DP)
                if (curAnchor != null && curAnchor.top > 0) {
                    val roomAbove = (curAnchor.top - gap - safeTopPx).coerceAtLeast(nonBodyChromePx + minBody)
                    return (roomAbove - nonBodyChromePx).coerceIn(minBody, defaultBodyCap)
                }
                return win?.let { w ->
                    ((w.bottom - w.top) - nonBodyChromePx - dp(16)).coerceIn(minBody, defaultBodyCap)
                } ?: defaultBodyCap
            }

            val initialBodyCapPx = computeBodyCapPx(anchor, lastSafeTop + dp(8), appWindow)

            val built = PromptCardBuilder.build(
                context = context,
                spec = spec,
                overlayMode = true,
                allowInlineEdit = false,
                maxBodyHeightCapPx = initialBodyCapPx,
                stackButtonsVertically = stackButtons,
                dockedSheetMode = false,
                drawableWidthPx = span.width,
                onChoice = { id -> finish(id) }
            )
            editView = built.editText
            val bodyScroll = built.bodyScroll
            val card = built.root

            val container = object : FrameLayout(context) {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (spec.cancelable && event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                        finish(null)
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
            }.apply {
                addView(card, FrameLayout.LayoutParams(span.width, FrameLayout.LayoutParams.WRAP_CONTENT))
            }

            var baseFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                if (spec.editable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                baseFlags = baseFlags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            }

            val params = WindowManager.LayoutParams(
                span.width,
                WindowManager.LayoutParams.WRAP_CONTENT,
                OverlayWindowSupport.resolvePromptWindowType(context),
                baseFlags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                x = span.left
                y = (initialScreenH - dp(BOTTOM_OFFSET_DP) - dp(220)).coerceAtLeast(dp(SAFE_TOP_FALLBACK_DP))
                windowAnimations = 0
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    blurBehindRadius = dp(BLUR_RADIUS_DP)
                }
                if (spec.editable) {
                    @Suppress("DEPRECATION")
                    softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                }
            }

            var settleRunnable: Runnable? = null

            fun reposition() {
                if (activeView !== container) return
                val curCfg = context.resources.configuration
                val curDm = context.resources.displayMetrics
                if (curCfg.orientation != initialOrientation || curDm.widthPixels != initialScreenW) {
                    finish(null)
                    return
                }
                val cardH = card.height.takeIf { it > 0 } ?: return
                val screenSafeTop = lastSafeTop + dp(8)
                val win = appWindow
                // Track nav vs IME inset separately so a stale ime.bottom never traps floating cards.
                val effectiveBottomInset = if (win != null) lastNavBottom else maxOf(lastNavBottom, lastImeBottom)
                val screenSafeBottom = (initialScreenH - effectiveBottomInset - dp(PromptStyle.NAV_CLEARANCE_DP))
                    .coerceAtLeast(screenSafeTop + 1)
                val curAnchor = anchor
                val hasInputAnchor = curAnchor != null && curAnchor.bottom > curAnchor.top
                // Stay snapped directly to anchor.top even if a short floating window has the IME open.
                val safeTop = if (win != null && !hasInputAnchor) {
                    maxOf(screenSafeTop, win.top + dp(8))
                } else {
                    screenSafeTop
                }
                val safeBottom = if (win != null) {
                    minOf(screenSafeBottom, win.bottom).coerceAtLeast(safeTop + 1)
                } else {
                    screenSafeBottom
                }
                bodyScroll?.maxHeightPx = computeBodyCapPx(curAnchor, safeTop, win)
                val clampedY = PromptStyle.computeFloatingCardY(
                    anchor = curAnchor,
                    cardHeightPx = cardH,
                    safeTopPx = safeTop,
                    safeBottomPx = safeBottom,
                    gapPx = gap
                )
                if (params.x != span.left || params.width != span.width || params.y != clampedY) {
                    params.x = span.left
                    params.width = span.width
                    params.y = clampedY
                    card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply { width = span.width }
                    try {
                        wm.updateViewLayout(container, params)
                    } catch (_: Exception) {
                    }
                }
            }

            fun runReanchorOnce(followUpDelayMs: Long? = null) {
                if (token != dialogToken || activeView !== container) return
                val cb = reanchorCallback ?: return
                val prevAnchorTop = anchor?.top
                cb(targetPkg) { fresh ->
                    handler.post {
                        if (token != dialogToken || activeView !== container || fresh == null) return@post
                        // Bug B: dismiss immediately if the host floating window closed or left floating mode.
                        if (appWindow != null && (fresh.window == null || !fresh.isFloating)) {
                            finish(null)
                            return@post
                        }
                        var moved = false
                        if (fresh.input != null && fresh.input != anchor) {
                            moved = fresh.input.top != prevAnchorTop
                            anchor = fresh.input
                        }
                        fresh.window?.takeIf { fresh.isFloating && it.right > it.left && it.bottom > it.top }?.let {
                            appWindow = it
                            activeWindowBounds = it
                        }
                        span = computeSpan()
                        reposition()
                        // Second settle pass catches closing-keyboard animations still mid-flight at 220ms.
                        if (followUpDelayMs != null && (moved || prevAnchorTop == null)) {
                            settleRunnable?.let { handler.removeCallbacks(it) }
                            val follow = Runnable { runReanchorOnce(followUpDelayMs = null) }
                            settleRunnable = follow
                            handler.postDelayed(follow, followUpDelayMs)
                        }
                    }
                }
            }

            fun scheduleReanchor() {
                if (token != dialogToken || activeView !== container) return
                if (reanchorCallback == null) return
                reanchorRunnable?.let { handler.removeCallbacks(it) }
                settleRunnable?.let { handler.removeCallbacks(it) }
                val r = Runnable { runReanchorOnce(followUpDelayMs = REANCHOR_SETTLE_DELAY_MS) }
                reanchorRunnable = r
                handler.postDelayed(r, REANCHOR_DELAY_MS)
            }

            container.setOnApplyWindowInsetsListener { _, insets ->
                val prevNav = lastNavBottom
                val prevIme = lastImeBottom
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val sys = insets.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    val nav = insets.getInsets(WindowInsets.Type.navigationBars())
                    val ime = insets.getInsets(WindowInsets.Type.ime())
                    lastSafeTop = sys.top
                    lastNavBottom = nav.bottom
                    lastImeBottom = ime.bottom
                } else {
                    @Suppress("DEPRECATION")
                    lastSafeTop = insets.systemWindowInsetTop
                    @Suppress("DEPRECATION")
                    val legacyBottom = insets.systemWindowInsetBottom
                    lastNavBottom = legacyBottom
                    lastImeBottom = legacyBottom
                }
                reposition()
                if (prevNav != lastNavBottom || prevIme != lastImeBottom) scheduleReanchor()
                insets
            }

            card.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if ((bottom - top) != (oldBottom - oldTop) || top == 0) {
                    reposition()
                }
            }

            try {
                wm.addView(container, params)
                activeView = container
                activeLatch = latch
                activePackage = targetPkg
                activeWindowBounds = appWindow
                shownAtMs = SystemClock.elapsedRealtime()
                reanchorTrigger = { handler.post { scheduleReanchor() } }
                windowStateApplier = { state ->
                    if (token == dialogToken && activeView === container) {
                        if (!state.visible) {
                            finish(null)
                        } else if (state.bounds != null && state.isFloating) {
                            appWindow = state.bounds
                            activeWindowBounds = state.bounds
                            span = computeSpan()
                            reposition()
                        } else if (appWindow != null && !state.isFloating) {
                            finish(null)
                        }
                    }
                }
                container.post {
                    container.requestApplyInsets()
                    reposition()
                    scheduleReanchor()
                }
                val watchdog = Runnable { finish(null) }
                watchdogRunnable = watchdog
                handler.postDelayed(watchdog, spec.timeoutMs)
            } catch (_: Exception) {
                activeView = null
                activeLatch = null
                activePackage = null
                activeWindowBounds = null
                latch.countDown()
            }
        }

        return try {
            val completed = latch.await(spec.timeoutMs + 1_000L, TimeUnit.MILLISECONDS)
            if (!completed || isPaused()) {
                dismiss()
                null
            } else {
                result.get()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            dismiss()
            null
        }
    }

    /** Immediately dismisses any active prompt and unblocks its caller with null. */
    fun dismiss() {
        synchronized(this) { dialogToken++ }
        val prevLatch = activeLatch
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissInternal()
        } else {
            handler.post { dismissInternal() }
        }
        prevLatch?.countDown()
    }

    private fun dismissInternal() {
        watchdogRunnable?.let { handler.removeCallbacks(it) }
        watchdogRunnable = null
        reanchorRunnable?.let { handler.removeCallbacks(it) }
        reanchorRunnable = null
        reanchorTrigger = null
        windowStateApplier = null
        activeView?.let { view ->
            try {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(view.windowToken, 0)
            } catch (_: Exception) {
            }
            try {
                view.visibility = View.GONE
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                wm?.removeView(view)
            } catch (_: Exception) {
            }
        }
        activeView = null
        activeLatch = null
        activePackage = null
        activeWindowBounds = null
        shownAtMs = 0L
    }

    companion object {
        private const val BOTTOM_OFFSET_DP = 76
        private const val ANCHOR_GAP_DP = 0
        private const val SAFE_TOP_FALLBACK_DP = 32
        private const val BLUR_RADIUS_DP = 20
        private const val HIDE_GRACE_MS = 450L
        private const val REANCHOR_DELAY_MS = 220L
        private const val REANCHOR_SETTLE_DELAY_MS = 260L
        private const val DEFAULT_TIMEOUT_MS = 60_000L
        private const val MIN_TIMEOUT_MS = 1_000L
        private const val MAX_TIMEOUT_MS = 120_000L
    }
}
