package com.anonymousx97.rei.service

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.View
import org.json.JSONObject

/**
 * Shared monochrome SwiftSlate palette, spec parser, ergonomic button order,
 * input-anchor layout math, and snapshot focus-bounds lookup reused by both
 * [com.anonymousx97.rei.service.ime.Dialog] and [PromptOverlay].
 *
 * Colors match `ui/theme/Theme.kt` and the approved HTML preview exactly (zero red/green).
 */
internal object PromptStyle {

    const val CARD_RADIUS_DP = 22
    const val BOX_RADIUS_DP = 12
    const val BTN_RADIUS_DP = 999
    const val BORDER_WIDTH_DP = 1.0f
    const val CARD_PAD_H_DP = 14
    const val CARD_PAD_V_DP = 12
    const val SECTION_GAP_DP = 10
    const val CONTENT_GAP_DP = 7
    const val PILL_HEIGHT_DP = 24
    const val PILL_ICON_DP = 13
    const val PILL_PAD_H_DP = 9
    const val PILL_LABEL_PAD_H_DP = 10
    const val PILL_ICON_GAP_DP = 5
    const val PILL_GAP_DP = 6
    const val ICON_CIRCLE_DP = 28
    const val ICON_GLYPH_DP = 15
    const val HEAD_PAD_H_DP = 13
    const val HEAD_PAD_V_DP = 8
    const val QUOTE_PAD_H_DP = 9
    const val QUOTE_PAD_V_DP = 6
    const val QUOTE_RADIUS_DP = 8
    const val QUOTE_BAR_W_DP = 2
    const val QUOTE_GAP_DP = 7
    const val BODY_PAD_H_DP = 12
    const val BODY_PAD_V_DP = 10
    const val MAX_BODY_HEIGHT_DP = 180
    const val MIN_BODY_HEIGHT_DP = 44
    const val SHEET_MIN_HEIGHT_DP = 210
    const val NAV_BAND_MIN_HEIGHT_DP = 36
    const val BTN_HEIGHT_DP = 38
    const val BTN_GAP_DP = 8
    const val BTN_PAD_H_DP = 10
    const val BTN_PAD_V_DP = 8
    const val SCALE_MIN_WIDTH_DP = 420f
    const val SCALE_MAX_WIDTH_DP = 900f
    const val SCALE_MAX_FACTOR = 1.25f
    const val MIN_CHIP_ROW_WIDTH_DP = 240
    const val NAV_CLEARANCE_DP = 5
    const val SIDE_MARGIN_DP = 6
    const val MIN_CARD_WIDTH_DP = 220
    const val FALLBACK_MAX_WIDTH_DP = 420
    const val MAX_COMPOSER_ROW_HEIGHT_DP = 100
    const val MAX_COMPOSER_PARENT_HOPS = 4
    const val MAX_COMPOSER_SIBLING_GAP_DP = 24
    const val WINDOW_CHANGE_THRESHOLD_DP = 20
    private const val FULLSCREEN_WIDTH_RATIO = 0.90f
    const val MAX_BUTTONS = 3
    const val MAX_TITLE_CHARS = 100
    const val MAX_SUBTITLE_CHARS = 80
    const val MAX_SLOT_TEXT_CHARS = 40
    const val MAX_SLOT_LABEL_CHARS = 80
    const val MAX_DETAILS_CHARS = 180
    const val MAX_BODY_CHARS = 2000
    const val MAX_BUTTON_LABEL_CHARS = 24

    data class Palette(
        val sheetBg: Int,
        val cardBg: Int,
        val overlayCardBg: Int,
        val headerBg: Int,
        val surface: Int,
        val surfaceVariant: Int,
        val rejectBg: Int,
        val outline: Int,
        val insertOutline: Int,
        val onSurface: Int,
        val onSurfaceVariant: Int,
        val secondary: Int,
        val primary: Int,
        val onPrimary: Int,
        val ripple: Int
    )

    data class BtnSpec(val id: String, val label: String, val primary: Boolean)

    /** Optional pill row rendered above the reply strip ([header]) or below the text box ([footer]). */
    data class MetaSlot(
        val icon: String? = null,
        val text: String? = null,
        val label: String? = null
    ) {
        fun isVisible(): Boolean =
            !icon.isNullOrBlank() || !text.isNullOrBlank() || !label.isNullOrBlank()
    }

    data class PromptSpec(
        val title: String,
        val subtitle: String?,
        val details: String?,
        val body: String,
        val editable: Boolean,
        val cancelable: Boolean,
        val timeoutMs: Long,
        val buttons: List<BtnSpec>,
        val header: MetaSlot? = null,
        val footer: MetaSlot? = null,
        val via: String = "auto"
    )

    data class AnchorSpan(val left: Int, val width: Int)

    /** Screen-space anchor context pairing the expanded input bar with its host app window. */
    data class PromptAnchor(
        val input: SnapshotBounds?,
        val window: SnapshotBounds?,
        val isFloating: Boolean,
        val targetPackage: String? = null
    )

    fun isDarkMode(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun palette(context: Context): Palette = palette(isDarkMode(context))

    fun palette(dark: Boolean): Palette = if (dark) {
        Palette(
            sheetBg = 0xFF161618.toInt(),
            cardBg = 0xFF1B1C20.toInt(),
            overlayCardBg = 0xF01B1C20.toInt(),
            headerBg = 0xFF24262C.toInt(),
            surface = 0xFF121316.toInt(),
            surfaceVariant = 0xFF24262C.toInt(),
            rejectBg = 0xFF282A30.toInt(),
            outline = 0xFF2E2F34.toInt(),
            insertOutline = 0xFF3A3B41.toInt(),
            onSurface = 0xFFE8EAED.toInt(),
            onSurfaceVariant = 0xFF9A9CA2.toInt(),
            secondary = 0xFFA8AAB0.toInt(),
            primary = 0xFFE6E8EC.toInt(),
            onPrimary = 0xFF000000.toInt(),
            ripple = 0x24FFFFFF
        )
    } else {
        Palette(
            sheetBg = 0xFFF6F6F9.toInt(),
            cardBg = 0xFFFCFCFD.toInt(),
            overlayCardBg = 0xF5FCFCFD.toInt(),
            headerBg = 0xFFECECF1.toInt(),
            surface = 0xFFF2F2F6.toInt(),
            surfaceVariant = 0xFFECECF1.toInt(),
            rejectBg = 0xFFECECF1.toInt(),
            outline = 0xFFD4D4DC.toInt(),
            insertOutline = 0xFFD4D4DC.toInt(),
            onSurface = 0xFF141418.toInt(),
            onSurfaceVariant = 0xFF5F6166.toInt(),
            secondary = 0xFF4C4E53.toInt(),
            primary = 0xFF141418.toInt(),
            onPrimary = 0xFFFFFFFF.toInt(),
            ripple = 0x1A000000
        )
    }

    /** Linearly scales visual density from `1.0f` (`<= 420dp`) up to `1.25f` (`>= 900dp`). */
    fun computeVisualScale(widthDp: Float): Float {
        val t = ((widthDp - SCALE_MIN_WIDTH_DP) / (SCALE_MAX_WIDTH_DP - SCALE_MIN_WIDTH_DP)).coerceIn(0f, 1f)
        return 1.0f + (SCALE_MAX_FACTOR - 1.0f) * t
    }

    /** Strips any active trigger prefix (longest-first) so pills display e.g. `py` instead of `.py`. */
    fun stripTriggerPrefix(raw: String, triggerPrefixes: List<String> = emptyList()): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val sorted = triggerPrefixes.filter { it.isNotEmpty() }.sortedByDescending { it.length }
        for (prefix in sorted) {
            if (trimmed.startsWith(prefix)) {
                val rest = trimmed.removePrefix(prefix).trim()
                if (rest.isNotEmpty()) return rest
            }
        }
        return trimmed
    }

    fun dpPx(context: Context, dp: Float): Int =
        (context.resources.displayMetrics.density * dp + 0.5f).toInt().coerceAtLeast(1)

    fun parseSpec(
        specJson: String,
        defaultTimeoutMs: Long,
        minTimeoutMs: Long,
        maxTimeoutMs: Long,
        triggerPrefixes: List<String> = listOf(".")
    ): PromptSpec? {
        val spec = try { JSONObject(specJson) } catch (_: Exception) { return null }
        val buttons = ArrayList<BtnSpec>()
        spec.optJSONArray("buttons")?.let { arr ->
            for (i in 0 until arr.length().coerceAtMost(MAX_BUTTONS)) {
                val b = arr.optJSONObject(i) ?: continue
                val id = b.optString("id", "").trim()
                val label = b.optString("label", "").trim().take(MAX_BUTTON_LABEL_CHARS)
                if (id.isNotEmpty() && label.isNotEmpty()) {
                    buttons.add(BtnSpec(id, label, b.optBoolean("primary", false)))
                }
            }
        }
        if (buttons.isEmpty()) buttons.add(BtnSpec("ok", "OK", true))
        val title = spec.optString("title", "").take(MAX_TITLE_CHARS)
        val subtitle = spec.optNonBlank("subtitle", MAX_SUBTITLE_CHARS)
        val hasHeader = spec.has("header")
        val hasFooter = spec.has("footer")
        val header = if (hasHeader) parseMetaSlot(spec.optJSONObject("header")) else null
        val footer = when {
            hasFooter -> parseMetaSlot(spec.optJSONObject("footer"))
            !hasHeader -> {
                val cmdText = stripTriggerPrefix(title, triggerPrefixes).ifBlank { null }
                if (cmdText != null || subtitle != null) {
                    MetaSlot(icon = "app", text = cmdText, label = subtitle)
                } else null
            }
            else -> null
        }
        val rawVia = spec.optString("via", "auto").trim().lowercase()
        val via = if (rawVia == "ime" || rawVia == "overlay") rawVia else "auto"
        return PromptSpec(
            title = title,
            subtitle = subtitle,
            details = spec.optNonBlank("details", MAX_DETAILS_CHARS),
            body = spec.optString("body", "").take(MAX_BODY_CHARS),
            editable = spec.optBoolean("editable", false),
            cancelable = spec.optBoolean("cancelable", true),
            timeoutMs = spec.optLong("timeout_ms", defaultTimeoutMs).coerceIn(minTimeoutMs, maxTimeoutMs),
            buttons = buttons,
            header = header,
            footer = footer,
            via = via
        )
    }

    private fun parseMetaSlot(obj: JSONObject?): MetaSlot? {
        if (obj == null) return null
        val slot = MetaSlot(
            icon = obj.optNonBlank("icon", 32),
            text = obj.optNonBlank("text", MAX_SLOT_TEXT_CHARS),
            label = obj.optNonBlank("label", MAX_SLOT_LABEL_CHARS)
        )
        return slot.takeIf { it.isVisible() }
    }

    /**
     * Ergonomic thumb-zone vertical order: `Reject` (top) -> secondary actions (`Insert`) ->
     * `primary` (`Send`) at the bottom closest to the thumb / input bar.
     */
    fun orderButtonsTopDown(buttons: List<BtnSpec>): List<BtnSpec> {
        val rejects = buttons.filter { isRejectButton(it) }
        val primaries = buttons.filter { it.primary && !isRejectButton(it) }
        val middles = buttons.filter { !it.primary && !isRejectButton(it) }
        return rejects + middles + primaries
    }

    fun isRejectButton(btn: BtnSpec): Boolean =
        btn.id.equals("reject", ignoreCase = true) || btn.id.equals("cancel", ignoreCase = true)

    /**
     * Fits the card edge-to-edge to [anchor] in window-local coordinates (never center-aligning
     * an anchored card away from its input box). Falls back to a centered bounded width when
     * [anchor] is null or empty.
     */
    fun computeAnchorSpan(
        anchor: SnapshotBounds?,
        windowLeftPx: Int,
        windowWidthPx: Int,
        sideMarginPx: Int,
        minWidthPx: Int,
        fallbackMaxWidthPx: Int
    ): AnchorSpan {
        val safeWindowW = windowWidthPx.coerceAtLeast(1)
        val safeMargin = sideMarginPx.coerceAtLeast(0).coerceAtMost(safeWindowW / 4)
        val maxUsableW = (safeWindowW - safeMargin * 2).coerceAtLeast(1)
        val effMinW = minWidthPx.coerceIn(1, maxUsableW)

        if (anchor != null && anchor.right > anchor.left) {
            val rawLeft = anchor.left - windowLeftPx
            val rawWidth = anchor.right - anchor.left
            val width = rawWidth.coerceIn(effMinW, maxUsableW)
            val maxLeft = (safeWindowW - safeMargin - width).coerceAtLeast(safeMargin)
            val left = rawLeft.coerceIn(safeMargin, maxLeft)
            return AnchorSpan(left = left, width = width)
        }
        val width = fallbackMaxWidthPx.coerceIn(effMinW, maxUsableW)
        val left = ((safeWindowW - width) / 2).coerceAtLeast(safeMargin)
        return AnchorSpan(left = left, width = width)
    }

    /** Snaps nearly full-width single-pane spans (`>= 90%`) flush edge-to-edge (`0 .. hostWidth`). */
    fun snapSpanIfNearFullWidth(span: AnchorSpan, hostWidthPx: Int): AnchorSpan {
        val safeW = hostWidthPx.coerceAtLeast(1)
        return if (span.width >= safeW * FULLSCREEN_WIDTH_RATIO) {
            AnchorSpan(left = 0, width = safeW)
        } else {
            span
        }
    }

    /** Prefers a dedicated narrower pane window (e.g. `[1024..2560]` on two-pane tablets) over a partial composer span. */
    fun pickDockedTargetBounds(
        input: SnapshotBounds?,
        window: SnapshotBounds?,
        hostWidthPx: Int
    ): SnapshotBounds? {
        if (window != null && (window.right - window.left) < hostWidthPx * FULLSCREEN_WIDTH_RATIO) {
            return window
        }
        return input ?: window
    }

    /**
     * Parses an optional raw screen dump embedded in `specJson` under `"dump"` (either a JSON
     * array of nodes, a `{"nodes":[...]}` object, or a JSON string of either). Reads strictly
     * geometry and visibility/focus flags — never reads or logs node `text`.
     */
    fun parseRawDumpEntries(specJson: String): List<SnapshotEntry>? {
        val root = try { JSONObject(specJson) } catch (_: Exception) { return null }
        if (!root.has("dump") || root.isNull("dump")) return null
        val nodesArr = when (val raw = root.opt("dump")) {
            null -> null
            is org.json.JSONArray -> raw
            is JSONObject -> raw.optJSONArray("nodes")
            is String -> {
                val trimmed = raw.trim()
                try {
                    when {
                        trimmed.startsWith("[") -> org.json.JSONArray(trimmed)
                        trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("nodes")
                        else -> null
                    }
                } catch (_: Exception) {
                    null
                }
            }
            else -> null
        } ?: return null

        val out = ArrayList<SnapshotEntry>(nodesArr.length().coerceAtMost(500))
        for (i in 0 until nodesArr.length().coerceAtMost(500)) {
            val n = nodesArr.optJSONObject(i) ?: continue
            val bArr = n.optJSONArray("b")
            val bObj = n.optJSONObject("bounds")
            val bounds = when {
                bArr != null && bArr.length() == 4 ->
                    SnapshotBounds(bArr.optInt(0), bArr.optInt(1), bArr.optInt(2), bArr.optInt(3))
                bObj != null ->
                    SnapshotBounds(bObj.optInt("left"), bObj.optInt("top"), bObj.optInt("right"), bObj.optInt("bottom"))
                else -> continue
            }
            if (bounds.right <= bounds.left || bounds.bottom <= bounds.top) continue
            val flags = HashSet<String>()
            n.optJSONArray("f")?.let { fa ->
                for (j in 0 until fa.length()) flags.add(fa.optString(j))
            }
            val isPassword = n.optBoolean("is_password", n.optBoolean("password", "password" in flags))
            val isVisible = n.optBoolean("is_visible", n.optBoolean("visible", "hidden" !in flags))
            val isEditable = n.optBoolean("is_editable", n.optBoolean("editable", "edit" in flags))
            val isFocused = n.optBoolean("is_focused", n.optBoolean("focused", "focused" in flags))
            val isEnabled = n.optBoolean("is_enabled", n.optBoolean("enabled", "disabled" !in flags))
            val ref = if (n.has("ref") && !n.isNull("ref")) n.optInt("ref") else null
            val parentRef = when {
                n.has("p") && !n.isNull("p") -> n.optInt("p")
                n.has("parent_ref") && !n.isNull("parent_ref") -> n.optInt("parent_ref")
                else -> null
            }
            out.add(
                SnapshotEntry(
                    ref = ref,
                    parentRef = parentRef,
                    depth = n.optInt("d", n.optInt("depth", 0)),
                    viewId = null,
                    className = null,
                    packageName = null,
                    text = null,
                    contentDesc = null,
                    hintText = null,
                    bounds = bounds,
                    actions = emptyList(),
                    isClickable = false,
                    isLongClickable = false,
                    isEditable = isEditable,
                    isScrollable = false,
                    isFocusable = false,
                    isFocused = isFocused,
                    isCheckable = false,
                    isChecked = false,
                    isSelected = false,
                    isEnabled = isEnabled,
                    isVisible = isVisible,
                    isPassword = isPassword
                )
            )
        }
        return out.takeIf { it.isNotEmpty() }
    }

    /**
     * Returns `true` strictly for detached floating/freeform windows. Fullscreen apps (even when
     * the soft keyboard shrinks their height) and edge-docked split-screen panes return `false`
     * so they keep using the docked `MediaImeService`.
     */
    fun isFloatingWindow(windowBounds: SnapshotBounds?, screenW: Int, screenH: Int): Boolean {
        if (windowBounds == null || screenW <= 0 || screenH <= 0) return false
        val w = windowBounds.right - windowBounds.left
        val h = windowBounds.bottom - windowBounds.top
        if (w <= 0 || h <= 0) return false
        val edgePx = (screenW * 0.03f).toInt().coerceAtLeast(12)
        val topPx = (screenH * 0.06f).toInt().coerceAtLeast(24)
        val bottomPx = (screenH * 0.08f).toInt().coerceAtLeast(32)
        val horizFloating = windowBounds.left > edgePx && windowBounds.right < screenW - edgePx
        val vertFloating = w < screenW * FULLSCREEN_WIDTH_RATIO &&
            windowBounds.top > topPx && windowBounds.bottom < screenH - bottomPx
        return horizFloating || vertFloating
    }

    fun shouldDismissOverlayOnWindowChange(
        activePackage: String?,
        eventPackage: String?,
        ownPackage: String,
        cachedImePackage: String?,
        elapsedSinceShownMs: Long,
        graceMs: Long
    ): Boolean {
        if (elapsedSinceShownMs < graceMs) return false
        if (eventPackage.isNullOrBlank()) return false
        if (eventPackage == ownPackage) return false
        if (!cachedImePackage.isNullOrBlank() && eventPackage == cachedImePackage) return false
        if (eventPackage == "com.android.systemui") return true
        return !activePackage.isNullOrBlank() && eventPackage != activePackage
    }

    /**
     * Returns `true` only when a floating window actually moves horizontally/vertically at its top
     * edge or changes width. Ignores `bottom`-only changes caused by the soft keyboard opening or
     * closing so the floating prompt re-anchors instead of auto-closing.
     */
    fun didWindowBoundsChangeSignificantly(
        oldBounds: SnapshotBounds?,
        newBounds: SnapshotBounds?,
        thresholdPx: Int
    ): Boolean {
        if (oldBounds == null || newBounds == null) return false
        val oldW = oldBounds.right - oldBounds.left
        val newW = newBounds.right - newBounds.left
        return kotlin.math.abs(oldBounds.left - newBounds.left) > thresholdPx ||
            kotlin.math.abs(oldBounds.top - newBounds.top) > thresholdPx ||
            kotlin.math.abs(oldW - newW) > thresholdPx
    }

    /**
     * App-agnostic check for widening an inner `EditText` (like `entry`) up to its single-row
     * composer pill/bar while stopping before chat-list containers or window boundaries.
     */
    fun shouldExpandComposerParent(
        entryBounds: SnapshotBounds,
        parentBounds: SnapshotBounds,
        windowBounds: SnapshotBounds?,
        maxRowHeightPx: Int
    ): Boolean {
        val parentW = parentBounds.right - parentBounds.left
        val parentH = parentBounds.bottom - parentBounds.top
        val entryH = (entryBounds.bottom - entryBounds.top).coerceAtLeast(1)
        if (parentW <= 0 || parentH <= 0) return false
        if (parentBounds.left > entryBounds.left + 8 || parentBounds.right < entryBounds.right - 8) return false
        if (parentBounds.top > entryBounds.top + 8 || parentBounds.bottom < entryBounds.bottom - 8) return false
        val maxAllowedH = maxOf((entryH * 2.2f).toInt(), maxRowHeightPx)
        if (parentH > maxAllowedH) return false
        if (windowBounds != null && windowBounds.right > windowBounds.left && windowBounds.bottom > windowBounds.top) {
            val winH = windowBounds.bottom - windowBounds.top
            if (parentH >= winH * 0.55f) return false
            if (parentBounds.left < windowBounds.left - 8 || parentBounds.right > windowBounds.right + 8) return false
        }
        return true
    }

    /**
     * Unions visible horizontal composer-row siblings overlapping [entryBounds]' vertical midpoint
     * (e.g. emoji + `entry` + attach + send when flattened directly under a container).
     * Prefers nodes sharing [entryParentRef] and expands only across adjacent horizontal gaps
     * (`<= maxGapPx`) so two-pane tablet layouts never pull left-pane rows into the chat span.
     */
    fun expandComposerRowWithSiblings(
        entryBounds: SnapshotBounds,
        entries: List<SnapshotEntry>?,
        windowBounds: SnapshotBounds?,
        maxRowHeightPx: Int,
        maxGapPx: Int = 0,
        entryParentRef: Int? = null
    ): SnapshotBounds {
        if (entries.isNullOrEmpty() || maxRowHeightPx <= 0) return entryBounds
        val entryH = (entryBounds.bottom - entryBounds.top).coerceAtLeast(1)
        val maxAllowedH = maxOf((entryH * 2.2f).toInt(), maxRowHeightPx)
        val midY = (entryBounds.top + entryBounds.bottom) * 0.5f
        val allCandidates = entries.filter { n ->
            if (!n.isVisible || n.isPassword) return@filter false
            val nb = n.bounds
            val nw = nb.right - nb.left
            val nh = nb.bottom - nb.top
            if (nw <= 0 || nh <= 0 || nh > maxAllowedH) return@filter false
            if (windowBounds != null && windowBounds.right > windowBounds.left) {
                if (nb.left < windowBounds.left - 8 || nb.right > windowBounds.right + 8) return@filter false
            }
            nb.top <= midY && nb.bottom >= midY
        }
        val candidates = if (entryParentRef != null) {
            allCandidates.filter { it.parentRef == entryParentRef }.ifEmpty { allCandidates }
        } else {
            allCandidates
        }

        var left = entryBounds.left
        var top = entryBounds.top
        var right = entryBounds.right
        var bottom = entryBounds.bottom
        if (maxGapPx <= 0) {
            for (n in candidates) {
                val nb = n.bounds
                left = minOf(left, nb.left)
                top = minOf(top, nb.top)
                right = maxOf(right, nb.right)
                bottom = maxOf(bottom, nb.bottom)
            }
            return SnapshotBounds(left, top, right, bottom)
        }

        val leftSide = candidates.filter { it.bounds.right <= left + maxGapPx && it.bounds.left < left }
            .sortedByDescending { it.bounds.right }
        for (n in leftSide) {
            val nb = n.bounds
            if (left - nb.right <= maxGapPx) {
                left = minOf(left, nb.left)
                top = minOf(top, nb.top)
                bottom = maxOf(bottom, nb.bottom)
            } else {
                break
            }
        }
        val rightSide = candidates.filter { it.bounds.left >= right - maxGapPx && it.bounds.right > right }
            .sortedBy { it.bounds.left }
        for (n in rightSide) {
            val nb = n.bounds
            if (nb.left - right <= maxGapPx) {
                right = maxOf(right, nb.right)
                top = minOf(top, nb.top)
                bottom = maxOf(bottom, nb.bottom)
            } else {
                break
            }
        }
        return SnapshotBounds(left, top, right, bottom)
    }

    /**
     * Finds the best visible non-password input box bounds from a RAM screen snapshot when direct
     * focus IPC returns nothing, then widens it across both compact parent rows and flattened
     * horizontal row siblings. Never reads or logs node text.
     */
    fun findInputAnchorInSnapshot(
        entries: List<SnapshotEntry>?,
        windowBounds: SnapshotBounds? = null,
        maxRowHeightPx: Int = 0,
        maxGapPx: Int = 0
    ): SnapshotBounds? {
        if (entries.isNullOrEmpty()) return null
        fun SnapshotEntry.usable(): Boolean =
            isVisible && !isPassword && bounds.right > bounds.left && bounds.bottom > bounds.top

        val chosen = entries.firstOrNull { it.usable() && it.isEditable && it.isFocused }
            ?: run {
                val editables = entries.filter { it.usable() && it.isEditable }
                when {
                    editables.isEmpty() -> return null
                    editables.size == 1 -> editables[0]
                    else -> editables.filter { it.isEnabled }.maxByOrNull { it.bounds.bottom }
                        ?: editables.maxByOrNull { it.bounds.bottom }
                }
            } ?: return null

        if (maxRowHeightPx <= 0) return chosen.bounds
        val byRef = entries.mapNotNull { e -> e.ref?.let { it to e } }.toMap()
        val entryBounds = chosen.bounds
        var best = entryBounds
        var current = chosen
        for (hop in 0 until MAX_COMPOSER_PARENT_HOPS) {
            val parent = current.parentRef?.let(byRef::get) ?: break
            if (shouldExpandComposerParent(entryBounds, parent.bounds, windowBounds, maxRowHeightPx)) {
                if ((parent.bounds.right - parent.bounds.left) >= (best.right - best.left)) {
                    best = parent.bounds
                }
                current = parent
            } else {
                break
            }
        }
        return expandComposerRowWithSiblings(
            entryBounds = best,
            entries = entries,
            windowBounds = windowBounds,
            maxRowHeightPx = maxRowHeightPx,
            maxGapPx = maxGapPx,
            entryParentRef = current.parentRef
        )
    }

    fun computeFloatingCardY(
        anchor: SnapshotBounds?,
        cardHeightPx: Int,
        safeTopPx: Int,
        safeBottomPx: Int,
        gapPx: Int
    ): Int {
        val maxY = (safeBottomPx - cardHeightPx).coerceAtLeast(safeTopPx)
        val rawY = if (anchor != null && anchor.bottom > anchor.top) {
            when {
                anchor.top - gapPx - cardHeightPx >= safeTopPx -> anchor.top - gapPx - cardHeightPx
                anchor.bottom + gapPx + cardHeightPx <= safeBottomPx -> anchor.bottom + gapPx
                else -> safeTopPx
            }
        } else {
            maxY
        }
        return rawY.coerceIn(safeTopPx, maxY)
    }

    fun roundedRect(fill: Int, radiusPx: Float, strokePx: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusPx
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    /** Top-rounded flat-bottom sheet background with a crisp top-only hairline border. */
    fun dockedSheetBackground(fill: Int, topBorder: Int, radiusPx: Float, strokePx: Int): Drawable {
        val radii = floatArrayOf(radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f)
        val borderLayer = GradientDrawable().apply {
            setColor(topBorder)
            cornerRadii = radii
        }
        val fillLayer = GradientDrawable().apply {
            setColor(fill)
            cornerRadii = radii
        }
        return LayerDrawable(arrayOf(borderLayer, fillLayer)).apply {
            setLayerInset(1, 0, strokePx.coerceAtLeast(1), 0, 0)
        }
    }

    fun disableForceDarkIfSupported(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            view.isForceDarkAllowed = false
        }
    }

    private fun JSONObject.optNonBlank(key: String, maxChars: Int): String? {
        if (!has(key) || isNull(key)) return null
        val cleaned = optString(key, "").trim {
            it.isWhitespace() || it == '\u00A0' || it == '\u200E' || it == '\u200F' || it == '\uFEFF'
        }
        return cleaned.takeIf { it.isNotEmpty() }?.take(maxChars)
    }
}
