package com.anonymousx97.rei.service.ime

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.anonymousx97.rei.manager.CommandManager
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.service.PromptCardBuilder
import com.anonymousx97.rei.service.PromptStyle
import com.anonymousx97.rei.service.ScreenBridge
import com.anonymousx97.rei.service.SnapshotBounds
import com.anonymousx97.rei.service.assistant.PromptAnchorResolver
import com.anonymousx97.rei.service.dp
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Monochrome SwiftSlate confirmation panel rendered inside
 * [com.anonymousx97.rei.service.MediaImeService]:
 * - **Docked (`!isFloating`):** edge-to-edge on single-pane screens (`>= 90%`) or constrained to
 *   the active chat/composer pane on two-pane/split screens, flat-bottom `210dp` Fill Box over a
 *   `cardWidth`-wide `maxOf(navBottom, 36dp)` bottom safe band (Option A).
 * - **Floating (`isFloating`):** 4-corner-rounded read-only card positioned inside the floating
 *   app's bounds directly above its composer bar inside the transparent `MATCH_PARENT` IME host
 *   (Gboard-floating style; zero app resize/pan via `onComputeInsets()`).
 */
internal object Dialog {

    private const val DEFAULT_TIMEOUT_MS = 60_000L
    private const val MIN_TIMEOUT_MS = 1_000L
    private const val MAX_TIMEOUT_MS = 120_000L
    private const val HIDE_GRACE_MS = 450L

    data class PendingPrompt(
        val specJson: String,
        val previousImeId: String,
        val resolvedInputSpan: SnapshotBounds? = null,
        val resolvedWindowBounds: SnapshotBounds? = null,
        val isFloating: Boolean = false,
        val createdAtMs: Long = SystemClock.elapsedRealtime(),
        val onChoice: (choice: String?) -> Unit
    ) {
        val completed = AtomicBoolean(false)
    }

    @Volatile
    var pendingPrompt: PendingPrompt? = null

    fun canCancelOnHide(prompt: PendingPrompt): Boolean =
        (SystemClock.elapsedRealtime() - prompt.createdAtMs) >= HIDE_GRACE_MS

    fun complete(prompt: PendingPrompt, choice: String?) {
        if (!prompt.completed.compareAndSet(false, true)) return
        if (pendingPrompt === prompt) pendingPrompt = null
        prompt.onChoice(choice)
    }

    /**
     * Attaches the confirmation UI into [host], scaled proportionally to the resolved chat/app
     * width (`drawableWidthPx = cardWidth`) and strictly bounded by Kotlin-resolved geometry.
     */
    @SuppressLint("RtlHardcoded")
    fun buildPanel(
        context: Context,
        host: FrameLayout,
        prompt: PendingPrompt,
        ignoreSpan: Boolean = false,
        onChoice: (String?) -> Unit
    ): View? {
        val spec = PromptStyle.parseSpec(
            specJson = prompt.specJson,
            defaultTimeoutMs = DEFAULT_TIMEOUT_MS,
            minTimeoutMs = MIN_TIMEOUT_MS,
            maxTimeoutMs = MAX_TIMEOUT_MS,
            triggerPrefixes = CommandManager.peekCachedPrefixes()
        ) ?: return null

        val dm0 = context.resources.displayMetrics
        val hostW0 = host.width.takeIf { it > 0 } ?: dm0.widthPixels
        val hostLoc0 = IntArray(2)
        host.getLocationOnScreen(hostLoc0)
        val pal = PromptStyle.palette(context)
        val minNavBandPx = context.dp(PromptStyle.NAV_BAND_MIN_HEIGHT_DP)
        val minCardW = context.dp(PromptStyle.MIN_CARD_WIDTH_DP)
        val sideMargin = context.dp(PromptStyle.SIDE_MARGIN_DP)

        val maxScrW0 = maxScreenWidthPx(context, hostW0)
        val validInput0 = if (ignoreSpan) null else validSpan(prompt.resolvedInputSpan, maxScrW0)
        val validWin0 = if (ignoreSpan) null else validSpan(prompt.resolvedWindowBounds, maxScrW0)
        val targetBounds0 = PromptStyle.pickDockedTargetBounds(validInput0, validWin0, hostW0)

        LogBuffer.log(
            "IME",
            "build floating=${prompt.isFloating} ignore=$ignoreSpan host=${hostW0}x${host.height} " +
                "loc=${hostLoc0[0]},${hostLoc0[1]} scrW=$maxScrW0 " +
                "in=${fmtBounds(validInput0)} win=${fmtBounds(validWin0)}"
        )

        if (prompt.isFloating && !ignoreSpan) {
            return buildFloatingPanel(
                context = context,
                host = host,
                spec = spec,
                inputSpan = validInput0,
                windowBounds = validWin0,
                hostW0 = hostW0,
                hostLoc0 = hostLoc0,
                sideMargin = sideMargin,
                minCardW = minCardW,
                minNavBandPx = minNavBandPx,
                onChoice = onChoice
            )
        }

        val initialSpan = computeDockedSpan(targetBounds0, hostLoc0[0], hostW0, minCardW)
        val built = PromptCardBuilder.build(
            context = context,
            spec = spec,
            overlayMode = false,
            allowInlineEdit = false,
            stackButtonsVertically = spec.buttons.size >= 3 && initialSpan.width < context.dp(PromptStyle.MIN_CHIP_ROW_WIDTH_DP),
            dockedSheetMode = true,
            drawableWidthPx = initialSpan.width,
            onChoice = { id -> onChoice(id) }
        )

        val sheetRoot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            PromptStyle.disableForceDarkIfSupported(this)
        }
        sheetRoot.addView(
            built.root,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        sheetRoot.addView(
            View(context).apply { setBackgroundColor(pal.outline) },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                PromptStyle.dpPx(context, 1.0f)
            )
        )
        val navBand = View(context).apply { setBackgroundColor(pal.sheetBg) }
        val navBandLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            minNavBandPx
        )
        sheetRoot.addView(navBand, navBandLp)

        val lp = FrameLayout.LayoutParams(
            initialSpan.width,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.LEFT
        ).apply {
            leftMargin = initialSpan.left
        }

        fun applyGeometry() {
            val dm = context.resources.displayMetrics
            val hostW = host.width.takeIf { it > 0 } ?: dm.widthPixels
            val hostLoc = IntArray(2)
            host.getLocationOnScreen(hostLoc)
            val maxScrW = maxScreenWidthPx(context, hostW)
            val bounds = if (ignoreSpan) null else {
                PromptStyle.pickDockedTargetBounds(
                    validSpan(prompt.resolvedInputSpan, maxScrW),
                    validSpan(prompt.resolvedWindowBounds, maxScrW),
                    hostW
                )
            }
            val span = computeDockedSpan(bounds, hostLoc[0], hostW, minCardW)
            if (lp.width != span.width || lp.leftMargin != span.left) {
                LogBuffer.log(
                    "IME",
                    "dock host=${hostW}x${host.height} loc=${hostLoc[0]},${hostLoc[1]} " +
                        "bounds=${fmtBounds(bounds)} span=${span.left}+${span.width}"
                )
                lp.width = span.width
                lp.leftMargin = span.left
                sheetRoot.layoutParams = lp
            }
        }

        host.addView(sheetRoot, lp)
        host.setOnApplyWindowInsetsListener { _, insets ->
            val navBottom = readNavBottom(insets)
            val nextNavH = maxOf(navBottom, minNavBandPx)
            if (navBandLp.height != nextNavH) {
                navBandLp.height = nextNavH
                navBand.layoutParams = navBandLp
            }
            applyGeometry()
            insets
        }
        host.post {
            host.requestApplyInsets()
            applyGeometry()
        }
        return sheetRoot
    }

    @SuppressLint("RtlHardcoded")
    private fun buildFloatingPanel(
        context: Context,
        host: FrameLayout,
        spec: PromptStyle.PromptSpec,
        inputSpan: SnapshotBounds?,
        windowBounds: SnapshotBounds?,
        hostW0: Int,
        hostLoc0: IntArray,
        sideMargin: Int,
        minCardW: Int,
        minNavBandPx: Int,
        onChoice: (String?) -> Unit
    ): View {
        val dm = context.resources.displayMetrics
        val anchorSpan = inputSpan ?: windowBounds
        val maxScrW0 = maxScreenWidthPx(context, hostW0)
        val span0 = PromptStyle.computeAnchorSpan(
            anchor = anchorSpan,
            windowLeftPx = hostLoc0[0],
            windowWidthPx = maxOf(hostW0, maxScrW0),
            sideMarginPx = sideMargin,
            minWidthPx = minCardW,
            fallbackMaxWidthPx = context.dp(PromptStyle.FALLBACK_MAX_WIDTH_DP)
        )
        val scale = PromptStyle.computeVisualScale(span0.width / dm.density.coerceAtLeast(0.5f))
        val stackButtons = spec.buttons.size >= 3 && span0.width < context.dp(PromptStyle.MIN_CHIP_ROW_WIDTH_DP)
        val chromePx = PromptCardBuilder.estimateChromeHeightPx(context, spec, stackButtons, scale)
        val defaultCap = PromptCardBuilder.defaultBodyCapPx(context, scale)
        val minBody = context.dp(PromptStyle.MIN_BODY_HEIGHT_DP)

        val built = PromptCardBuilder.build(
            context = context,
            spec = spec,
            overlayMode = false,
            allowInlineEdit = false,
            maxBodyHeightCapPx = defaultCap,
            stackButtonsVertically = stackButtons,
            dockedSheetMode = false,
            drawableWidthPx = span0.width,
            onChoice = { id -> onChoice(id) }
        )
        val card = built.root
        val bodyScroll = built.bodyScroll
        val lp = FrameLayout.LayoutParams(
            span0.width,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.LEFT
        ).apply {
            leftMargin = span0.left
            val estBottom = windowBounds?.let {
                val composerH = inputSpan?.let { s -> (s.bottom - s.top).coerceIn(context.dp(40), context.dp(96)) } ?: context.dp(56)
                it.bottom - hostLoc0[1] - composerH
            } ?: inputSpan?.let { it.top - hostLoc0[1] }
                ?: (dm.heightPixels - maxOf(minNavBandPx, context.dp(36)))
            topMargin = (estBottom - (chromePx + minBody)).coerceAtLeast(context.dp(8))
        }

        var lastSafeTop = context.dp(32)
        var lastNavBottom = 0

        fun applyFloatingGeometry() {
            val hostW = host.width.takeIf { it > 0 } ?: maxScreenWidthPx(context, dm.widthPixels)
            val hostH = host.height.takeIf { it > 0 } ?: maxScreenHeightPx(context, dm.heightPixels)
            val hostLoc = IntArray(2)
            host.getLocationOnScreen(hostLoc)
            // Ignore transient slide-in/animation offsets when host is already full-width.
            val offX = if (hostLoc[0] in 0..(hostW / 4)) hostLoc[0] else 0
            val offY = if (hostLoc[1] in 0..(hostH / 4)) hostLoc[1] else 0
            val span = PromptStyle.computeAnchorSpan(
                anchor = anchorSpan,
                windowLeftPx = offX,
                windowWidthPx = hostW,
                sideMarginPx = sideMargin,
                minWidthPx = minCardW,
                fallbackMaxWidthPx = context.dp(PromptStyle.FALLBACK_MAX_WIDTH_DP)
            )
            val localAnchor = inputSpan?.let {
                SnapshotBounds(
                    left = it.left - offX,
                    top = it.top - offY,
                    right = it.right - offX,
                    bottom = it.bottom - offY
                )
            }
            val localWin = windowBounds?.let {
                SnapshotBounds(
                    left = it.left - offX,
                    top = it.top - offY,
                    right = it.right - offX,
                    bottom = it.bottom - offY
                )
            }
            val safeTop = (lastSafeTop - offY).coerceAtLeast(0) + context.dp(8)
            val screenSafeBottom = (hostH - maxOf(lastNavBottom, minNavBandPx)).coerceAtLeast(safeTop + 1)
            val safeBottom = if (localWin != null && localWin.bottom > safeTop) {
                minOf(screenSafeBottom, localWin.bottom).coerceAtLeast(safeTop + 1)
            } else {
                screenSafeBottom
            }
            // When Gboard closes, our floating IME reports contentTopInsets = totalH so the
            // floating app slides back down to its un-keyboarded bounds. Anchor to the lowered
            // bottom of the floating window (minus composer height) instead of the stale pre-swap
            // input.top so the card doesn't hover in the middle of the chat.
            val effectiveAnchor = if (localWin != null && localAnchor != null) {
                val composerH = (localAnchor.bottom - localAnchor.top).coerceIn(context.dp(40), context.dp(96))
                val loweredTop = (safeBottom - composerH).coerceAtLeast(safeTop)
                SnapshotBounds(localAnchor.left, loweredTop, localAnchor.right, safeBottom)
            } else {
                localAnchor
            }
            val nextCap = if (effectiveAnchor != null && effectiveAnchor.top > 0) {
                val roomAbove = (effectiveAnchor.top - safeTop).coerceAtLeast(chromePx + minBody)
                (roomAbove - chromePx).coerceIn(minBody, defaultCap)
            } else {
                (safeBottom - safeTop - chromePx).coerceIn(minBody, defaultCap)
            }
            bodyScroll?.maxHeightPx = nextCap
            val cardH = card.height.takeIf { it > 0 } ?: (chromePx + minBody)
            val topY = PromptStyle.computeFloatingCardY(
                anchor = effectiveAnchor,
                cardHeightPx = cardH,
                safeTopPx = safeTop,
                safeBottomPx = safeBottom,
                gapPx = 0
            )
            if (lp.width != span.width || lp.leftMargin != span.left || lp.topMargin != topY) {
                lp.width = span.width
                lp.leftMargin = span.left
                lp.topMargin = topY
                card.layoutParams = lp
                LogBuffer.log(
                    "IME",
                    "float host=${hostW}x$hostH loc=${hostLoc[0]},${hostLoc[1]} " +
                        "span=${span.left}+${span.width} topY=$topY cardH=$cardH safe=$safeTop..$safeBottom"
                )
            }
        }

        host.addView(card, lp)
        val floatHostListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) applyFloatingGeometry()
        }
        host.addOnLayoutChangeListener(floatHostListener)
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                host.removeOnLayoutChangeListener(floatHostListener)
            }
        })
        card.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if ((b - t) != (ob - ot)) applyFloatingGeometry()
        }
        host.setOnApplyWindowInsetsListener { _, insets ->
            lastSafeTop = readSysTop(insets)
            lastNavBottom = readNavBottom(insets)
            applyFloatingGeometry()
            insets
        }
        host.post {
            host.requestApplyInsets()
            applyFloatingGeometry()
        }
        return card
    }

    /** Swaps to `MediaImeService` (API 30+) using Kotlin-resolved chat/window bounds. */
    fun showPrompt(
        service: AccessibilityService,
        screenBridge: ScreenBridge?,
        handler: Handler,
        swapLock: Any,
        onActiveImeChanged: (String?) -> Unit,
        specJson: String,
        preResolvedAnchor: PromptStyle.PromptAnchor? = null,
        isPaused: () -> Boolean
    ): Pair<Boolean, String?> {
        if (isPaused()) return true to null
        if (Looper.myLooper() == Looper.getMainLooper()) return false to null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false to null
        if (!ImeCommon.isImeEnabled(service)) return false to null

        val spec = PromptStyle.parseSpec(
            specJson = specJson,
            defaultTimeoutMs = DEFAULT_TIMEOUT_MS,
            minTimeoutMs = MIN_TIMEOUT_MS,
            maxTimeoutMs = MAX_TIMEOUT_MS,
            triggerPrefixes = CommandManager.peekCachedPrefixes()
        ) ?: return false to null

        val resolvedAnchor = when {
            preResolvedAnchor != null && (preResolvedAnchor.input != null || preResolvedAnchor.window != null) ->
                preResolvedAnchor
            screenBridge != null ->
                PromptAnchorResolver.resolveForIme(service, screenBridge, specJson)
            else -> {
                val entries = PromptStyle.parseRawDumpEntries(specJson)
                val input = PromptStyle.findInputAnchorInSnapshot(
                    entries = entries,
                    windowBounds = null,
                    maxRowHeightPx = service.dp(PromptStyle.MAX_COMPOSER_ROW_HEIGHT_DP),
                    maxGapPx = service.dp(PromptStyle.MAX_COMPOSER_SIBLING_GAP_DP)
                )
                PromptStyle.PromptAnchor(input = input, window = null, isFloating = false)
            }
        }

        val resultRef = AtomicReference<String?>(null)
        val started = ImeCommon.runGuardedSwap(
            service = service,
            handler = handler,
            swapLock = swapLock,
            onActiveImeChanged = onActiveImeChanged,
            timeoutMs = spec.timeoutMs,
            tag = "dialog",
            onBeforeSwitch = { prev, latch ->
                pendingPrompt = PendingPrompt(
                    specJson = specJson,
                    previousImeId = prev,
                    resolvedInputSpan = resolvedAnchor.input,
                    resolvedWindowBounds = resolvedAnchor.window,
                    isFloating = resolvedAnchor.isFloating
                ) { choice ->
                    resultRef.compareAndSet(null, choice)
                    latch.countDown()
                }
            },
            onCleanup = { pendingPrompt = null }
        )
        return if (!started) false to null else true to if (isPaused()) null else resultRef.get()
    }

    private fun computeDockedSpan(
        bounds: SnapshotBounds?,
        hostLeftPx: Int,
        hostWidthPx: Int,
        minCardWidthPx: Int
    ): PromptStyle.AnchorSpan {
        if (bounds == null) return PromptStyle.AnchorSpan(left = 0, width = hostWidthPx.coerceAtLeast(1))
        val span = PromptStyle.computeAnchorSpan(
            anchor = bounds,
            windowLeftPx = hostLeftPx,
            windowWidthPx = hostWidthPx,
            sideMarginPx = 0,
            minWidthPx = minCardWidthPx,
            fallbackMaxWidthPx = hostWidthPx
        )
        return PromptStyle.snapSpanIfNearFullWidth(span, hostWidthPx)
    }

    internal fun maxScreenWidthPx(context: Context, hostWidthPx: Int): Int {
        val dmW = context.resources.displayMetrics.widthPixels
        val wmW = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds?.width() ?: 0
            } catch (_: Exception) {
                0
            }
        } else {
            0
        }
        return maxOf(hostWidthPx, dmW, wmW)
    }

    internal fun maxScreenHeightPx(context: Context, fallbackHeightPx: Int): Int {
        val wmH = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds?.height() ?: 0
            } catch (_: Exception) {
                0
            }
        } else {
            0
        }
        return maxOf(fallbackHeightPx, wmH)
    }

    private fun fmtBounds(b: SnapshotBounds?): String =
        if (b == null) "null" else "[${b.left},${b.top},${b.right},${b.bottom}]"

    private fun validSpan(bounds: SnapshotBounds?, screenWidthPx: Int): SnapshotBounds? =
        bounds?.takeIf { it.right > it.left && it.left >= -8 && it.right <= screenWidthPx + 8 }

    private fun readNavBottom(insets: WindowInsets): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        } else {
            @Suppress("DEPRECATION")
            insets.systemWindowInsetBottom
        }

    private fun readSysTop(insets: WindowInsets): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).top
        } else {
            @Suppress("DEPRECATION")
            insets.systemWindowInsetTop
        }
}
