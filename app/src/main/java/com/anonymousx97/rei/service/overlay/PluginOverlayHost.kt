package com.anonymousx97.rei.service.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import com.anonymousx97.rei.mem.MemStore
import com.anonymousx97.rei.service.OverlayWindowSupport
import com.anonymousx97.rei.service.PromptStyle
import com.anonymousx97.rei.service.SnapshotBounds
import com.anonymousx97.rei.service.TargetWindowState
import com.anonymousx97.rei.service.dp

/**
 * Manages custom HTML-like plugin overlays drawn via `TYPE_APPLICATION_OVERLAY` (below QS/shade),
 * bounded strictly to the target app's pane, always `FLAG_NOT_FOCUSABLE`.
 *
 * - Supports in-place updates by `id`, `duration_ms` auto-dismiss (`0` = unlimited until closed),
 *   owner-scoped cleanup (`persist = false` killed when the command ends; `persist = true` kept
 *   until Pause, target app close/cover, screen off, `:python` disconnect, or explicit dismiss).
 * - Never falls back to `TYPE_ACCESSIBILITY_OVERLAY`.
 */
internal class PluginOverlayHost(
    private val context: Context,
    private val handler: Handler,
    private val memStore: MemStore,
    private val onAction: (overlayId: String, moduleId: String?, ownerId: String?, action: TapAction, nodeId: String?, selectedIds: List<String>) -> Unit,
    private val onDismissed: (overlayId: String) -> Unit
) {
    private class Entry(
        val id: String,
        val moduleId: String?,
        val ownerId: String?,
        val persist: Boolean,
        var targetPackage: String?,
        var anchor: PromptStyle.PromptAnchor?,
        var pane: SnapshotBounds,
        var spec: OverlaySpec,
        val rootView: FrameLayout,
        val params: WindowManager.LayoutParams,
        var timerRunnable: Runnable? = null,
        var hiddenByAppSwitch: Boolean = false
    )

    private val entries = LinkedHashMap<String, Entry>()

    fun isActive(): Boolean = entries.isNotEmpty()

    fun activeTargetPackages(): List<String> =
        entries.values.mapNotNull { it.targetPackage }.distinct()

    /**
     * Parses [specJson] and pre-decodes referenced `MemStore` bitmaps (safe to call off-thread),
     * then attaches/updates the overlay on the main thread. Returns `(true, null)` on success
     * or `(false, errorCode)`.
     */
    fun draw(
        ownerId: String?,
        moduleId: String?,
        specJson: String,
        anchor: PromptStyle.PromptAnchor?
    ): Pair<Boolean, String?> {
        val windowType = OverlayWindowSupport.resolveNonInteractiveWindowType(context)
        val spec = OverlaySpecParser.parse(specJson) ?: return false to "invalid_spec"
        if (windowType == null) {
            spec.fallbackToast?.let { msg ->
                handler.post { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
            }
            return false to "overlay_permission_missing"
        }
        val bitmaps = OverlayNodeBuilder.decodeBitmaps(memStore, spec.root)
        handler.post {
            showOnMain(ownerId, moduleId, spec, anchor, bitmaps, windowType)
        }
        return true to null
    }

    fun dismiss(overlayId: String): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { dismiss(overlayId) }
            return true
        }
        return removeEntry(overlayId, notify = true)
    }

    /** Kills non-persistent overlays owned by [ownerId] when its command finishes. */
    fun dismissByOwner(ownerId: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { dismissByOwner(ownerId) }
            return
        }
        val toRemove = entries.values
            .filter { !it.persist && it.ownerId == ownerId }
            .map { it.id }
        toRemove.forEach { removeEntry(it, notify = true) }
    }

    fun dismissAll() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { dismissAll() }
            return
        }
        val ids = entries.keys.toList()
        ids.forEach { removeEntry(it, notify = true) }
    }

    fun applyTargetWindowState(pkg: String, state: TargetWindowState) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { applyTargetWindowState(pkg, state) }
            return
        }
        val dm = context.resources.displayMetrics
        for (entry in entries.values) {
            if (entry.targetPackage != pkg) continue
            entry.hiddenByAppSwitch = !state.visible
            if (!state.visible) {
                entry.rootView.visibility = View.GONE
                continue
            }
            state.bounds?.let { b ->
                val nextAnchor = PromptStyle.PromptAnchor(
                    input = entry.anchor?.input?.takeIf { !state.isFloating },
                    window = b,
                    isFloating = state.isFloating,
                    targetPackage = pkg
                )
                entry.anchor = nextAnchor
                entry.pane = OverlayWindowSupport.computePaneBounds(nextAnchor, dm.widthPixels, dm.heightPixels)
            }
            entry.rootView.visibility = View.VISIBLE
            positionEntry(entry)
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun showOnMain(
        ownerId: String?,
        moduleId: String?,
        spec: OverlaySpec,
        anchor: PromptStyle.PromptAnchor?,
        bitmaps: Map<String, Bitmap>,
        windowType: Int
    ) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val existing = entries[spec.id]
        if (existing == null && entries.size >= OverlaySpecParser.MAX_OVERLAYS) {
            entries.keys.firstOrNull()?.let { removeEntry(it, notify = true) }
        }

        val dm = context.resources.displayMetrics
        val effAnchor = anchor ?: existing?.anchor
        val pane = OverlayWindowSupport.computePaneBounds(effAnchor, dm.widthPixels, dm.heightPixels)
        val paneW = (pane.right - pane.left).coerceAtLeast(1)
        val paneH = (pane.bottom - pane.top).coerceAtLeast(1)
        val maxHPx = minOf(context.dp(spec.maxHeightDp), (paneH - context.dp(24)).coerceAtLeast(context.dp(48)))
        val contentWidthPx = when (val ws = spec.widthSpec) {
            DimSpec.Match -> (paneW - context.dp(16)).coerceAtLeast(context.dp(80))
            is DimSpec.Dp -> context.dp(ws.value).coerceIn(context.dp(48), paneW)
            is DimSpec.Fraction -> (paneW * ws.value).toInt().coerceIn(context.dp(48), paneW)
            DimSpec.Wrap -> ViewGroup.LayoutParams.WRAP_CONTENT
        }
        val childPaneW = if (contentWidthPx > 0) contentWidthPx else paneW

        val built = OverlayNodeBuilder.build(
            context = context,
            root = spec.root,
            paneWidthPx = childPaneW,
            bitmaps = bitmaps
        ) { action, nodeId, selectedIds ->
            val current = entries[spec.id] ?: return@build
            if (action is TapAction.Dismiss) {
                removeEntry(spec.id, notify = true)
            } else {
                val shouldDismiss = when (action) {
                    is TapAction.CommitMedia -> action.dismiss
                    is TapAction.CopyText -> action.dismiss
                    is TapAction.InsertText -> action.dismiss
                    is TapAction.PythonCallback -> action.dismiss
                    else -> false
                }
                onAction(spec.id, current.moduleId, current.ownerId, action, nodeId, selectedIds)
                if (shouldDismiss) removeEntry(spec.id, notify = true)
            }
        }

        val container = existing?.rootView ?: object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cap = (tag as? Int) ?: maxHPx
                val mode = MeasureSpec.getMode(heightMeasureSpec)
                val size = MeasureSpec.getSize(heightMeasureSpec)
                val boundedH = if (mode == MeasureSpec.UNSPECIFIED) cap else minOf(size, cap)
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(boundedH, MeasureSpec.AT_MOST))
            }
        }
        container.tag = maxHPx
        container.removeAllViews()
        container.addView(
            built,
            FrameLayout.LayoutParams(
                if (contentWidthPx > 0) FrameLayout.LayoutParams.MATCH_PARENT else FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!spec.touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE

        val params = existing?.params ?: WindowManager.LayoutParams(
            contentWidthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            windowAnimations = 0
        }
        params.width = contentWidthPx
        params.flags = flags

        val entry = if (existing != null) {
            existing.timerRunnable?.let { handler.removeCallbacks(it) }
            existing.timerRunnable = null
            existing.spec = spec
            existing.anchor = effAnchor
            existing.targetPackage = effAnchor?.targetPackage
            existing.pane = pane
            existing
        } else {
            Entry(
                id = spec.id,
                moduleId = moduleId,
                ownerId = ownerId,
                persist = spec.persist,
                targetPackage = effAnchor?.targetPackage,
                anchor = effAnchor,
                pane = pane,
                spec = spec,
                rootView = container,
                params = params
            ).also { created ->
                container.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
                    if ((r - l) != (oldR - oldL) || (b - t) != (oldB - oldT)) {
                        positionEntry(created)
                    }
                }
            }
        }

        val added = try {
            if (existing == null) {
                wm.addView(container, params)
                entries[spec.id] = entry
            } else {
                wm.updateViewLayout(container, params)
            }
            true
        } catch (_: Exception) {
            entries.remove(spec.id)
            false
        }
        if (!added) return

        container.visibility = if (entry.hiddenByAppSwitch) View.GONE else View.VISIBLE
        positionEntry(entry)

        if (spec.durationMs > 0L) {
            val r = Runnable { removeEntry(spec.id, notify = true) }
            entry.timerRunnable = r
            handler.postDelayed(r, spec.durationMs)
        }
    }

    private fun positionEntry(entry: Entry) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val dm = context.resources.displayMetrics
        val pane = entry.pane
        val paneW = (pane.right - pane.left).coerceAtLeast(1)
        val measuredW = entry.rootView.width.takeIf { it > 0 } ?: run {
            val wSpec = if (entry.params.width > 0) {
                View.MeasureSpec.makeMeasureSpec(entry.params.width, View.MeasureSpec.EXACTLY)
            } else {
                View.MeasureSpec.makeMeasureSpec(paneW, View.MeasureSpec.AT_MOST)
            }
            entry.rootView.measure(wSpec, View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST))
            entry.rootView.measuredWidth
        }
        val measuredH = entry.rootView.height.takeIf { it > 0 } ?: entry.rootView.measuredHeight
        val isFloating = entry.anchor?.isFloating == true
        val safeTop = if (isFloating || pane.top > context.dp(24)) pane.top + context.dp(12) else context.dp(40)
        val safeBottom = if (isFloating) pane.bottom - context.dp(12) else pane.bottom - context.dp(16)
        val (px, py) = OverlayWindowSupport.computeOverlayPosition(
            pane = pane,
            contentW = measuredW,
            contentH = measuredH,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom.coerceAtLeast(safeTop + 1),
            offsetXPx = context.dp(entry.spec.placement.offsetXDp),
            offsetYPx = context.dp(entry.spec.placement.offsetYDp),
            placement = entry.spec.placement
        )
        if (entry.params.x != px || entry.params.y != py) {
            entry.params.x = px
            entry.params.y = py
            try {
                wm.updateViewLayout(entry.rootView, entry.params)
            } catch (_: Exception) {
            }
        }
    }

    private fun removeEntry(id: String, notify: Boolean): Boolean {
        val entry = entries.remove(id) ?: return false
        entry.timerRunnable?.let { handler.removeCallbacks(it) }
        entry.timerRunnable = null
        try {
            entry.rootView.visibility = View.GONE
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.removeView(entry.rootView)
        } catch (_: Exception) {
        }
        if (notify) onDismissed(id)
        return true
    }
}
