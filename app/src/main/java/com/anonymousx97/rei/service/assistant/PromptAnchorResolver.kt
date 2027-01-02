package com.anonymousx97.rei.service.assistant

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.anonymousx97.rei.manager.LogBuffer
import com.anonymousx97.rei.service.OverlayWindowSupport
import com.anonymousx97.rei.service.PromptStyle
import com.anonymousx97.rei.service.ScreenBridge
import com.anonymousx97.rei.service.SnapshotBounds
import com.anonymousx97.rei.service.SnapshotOptions
import com.anonymousx97.rei.service.TargetWindowState
import com.anonymousx97.rei.service.dp

/**
 * Resolves the host app window bounds, floating/freeform state, and expanded single-row
 * composer bar bounds off the main thread. Reused by `SessionSendOps` and `PythonSessionBridge`.
 *
 * Prefers `AccessibilityWindowInfo` (`TYPE_APPLICATION`) bounds so an open soft keyboard never
 * shrinks the detected app window rectangle. Logs geometry only (never user text).
 */
internal object PromptAnchorResolver {

    @Suppress("DEPRECATION")
    fun resolve(
        service: AccessibilityService,
        screenBridge: ScreenBridge,
        directTarget: AccessibilityNodeInfo?,
        expectedPackage: String? = null
    ): PromptStyle.PromptAnchor {
        val (targetPkg, rootWindowBounds) = readActiveRootInfo(service)
        val pkg = expectedPackage ?: try {
            directTarget?.packageName?.toString()
        } catch (_: Exception) {
            null
        } ?: targetPkg
        val winInfoBounds = readApplicationWindowBounds(service, pkg)
        val targetMissing = !expectedPackage.isNullOrBlank() &&
            winInfoBounds == null &&
            !targetPkg.isNullOrBlank() &&
            targetPkg != expectedPackage &&
            targetPkg != service.packageName
        val windowBounds = if (targetMissing) null else (winInfoBounds ?: rootWindowBounds)
        val (screenW, screenH) = readDisplaySize(service)
        val isFloating = !targetMissing && PromptStyle.isFloatingWindow(windowBounds, screenW, screenH)
        val maxRowH = service.dp(PromptStyle.MAX_COMPOSER_ROW_HEIGHT_DP)
        val maxGapPx = service.dp(PromptStyle.MAX_COMPOSER_SIBLING_GAP_DP)

        val snapNodes = screenBridge.snapshot(SnapshotOptions(raw = false))?.nodes
        val fromSnapshot = PromptStyle.findInputAnchorInSnapshot(
            entries = snapNodes,
            windowBounds = windowBounds,
            maxRowHeightPx = maxRowH,
            maxGapPx = maxGapPx
        )
        // Prefer snapshot-based resolution so frame 1 matches resolveForIme() and the post-layout
        // reanchor callback (which passes directTarget = null), avoiding narrow-then-snap jumps.
        val inputBounds = fromSnapshot ?: directTarget?.let { expandNodeToComposer(it, windowBounds, maxRowH) }?.let {
            PromptStyle.expandComposerRowWithSiblings(
                entryBounds = it,
                entries = snapNodes,
                windowBounds = windowBounds,
                maxRowHeightPx = maxRowH,
                maxGapPx = maxGapPx
            )
        }
        LogBuffer.log(
            "Prompt",
            "pkg=${pkg.orEmpty()} win=${fmt(windowBounds)} src=${if (winInfoBounds != null) "winfo" else "root"} " +
                "scr=${screenW}x$screenH in=${fmt(inputBounds)} floating=$isFloating"
        )
        return PromptStyle.PromptAnchor(
            input = inputBounds,
            window = windowBounds,
            isFloating = isFloating,
            targetPackage = pkg
        )
    }

    /**
     * Resolves composer-bar + host window bounds + floating state strictly in Kotlin before
     * switching to `MediaImeService`: parses a raw `"dump"` payload from [specJson] if present,
     * otherwise captures a live RAM snapshot via [screenBridge]. Never reads bounds from Python.
     */
    fun resolveForIme(
        service: AccessibilityService,
        screenBridge: ScreenBridge,
        specJson: String
    ): PromptStyle.PromptAnchor {
        val (targetPkg, rootWin) = readActiveRootInfo(service)
        val windowBounds = readApplicationWindowBounds(service, targetPkg) ?: rootWin
        val (screenW, screenH) = readDisplaySize(service)
        val isFloating = PromptStyle.isFloatingWindow(windowBounds, screenW, screenH)
        val maxRowH = service.dp(PromptStyle.MAX_COMPOSER_ROW_HEIGHT_DP)
        val maxGapPx = service.dp(PromptStyle.MAX_COMPOSER_SIBLING_GAP_DP)
        val dumpEntries = PromptStyle.parseRawDumpEntries(specJson)
        val fromDump = dumpEntries?.let {
            PromptStyle.findInputAnchorInSnapshot(
                entries = it,
                windowBounds = windowBounds,
                maxRowHeightPx = maxRowH,
                maxGapPx = maxGapPx
            )
        }
        val resolved = fromDump ?: PromptStyle.findInputAnchorInSnapshot(
            entries = screenBridge.snapshot(SnapshotOptions(raw = false))?.nodes,
            windowBounds = windowBounds,
            maxRowHeightPx = maxRowH,
            maxGapPx = maxGapPx
        )
        LogBuffer.log(
            "IME",
            "anchor src=${if (fromDump != null) "dump" else "live"} win=${fmt(windowBounds)} " +
                "in=${fmt(resolved)} floating=$isFloating"
        )
        return PromptStyle.PromptAnchor(
            input = resolved,
            window = windowBounds,
            isFloating = isFloating,
            targetPackage = targetPkg
        )
    }

    fun resolveInputSpanFromSpecOrDump(
        service: AccessibilityService,
        screenBridge: ScreenBridge,
        specJson: String
    ): SnapshotBounds? = resolveForIme(service, screenBridge, specJson).input

    fun readWindowBoundsForPackage(service: AccessibilityService, pkg: String?): SnapshotBounds? =
        readApplicationWindowBounds(service, pkg) ?: readActiveRootInfo(service).second

    /**
     * Inspects all interactive `TYPE_APPLICATION` windows off-thread to tell whether [targetPkg]
     * is still visible on screen (even if unfocused, e.g. user tapped outside a floating window),
     * its latest bounds, and whether a higher-layer app window covers it.
     */
    fun inspectTargetWindow(service: AccessibilityService, targetPkg: String?): TargetWindowState {
        if (targetPkg.isNullOrBlank()) {
            return TargetWindowState(bounds = null, visible = true, focused = true, covered = false, isFloating = false)
        }
        val wins = try {
            service.windows
        } catch (_: Exception) {
            return TargetWindowState(bounds = null, visible = false, focused = false, covered = false, isFloating = false)
        } ?: return TargetWindowState(bounds = null, visible = false, focused = false, covered = false, isFloating = false)

        data class AppWin(val pkg: String?, val bounds: SnapshotBounds, val layer: Int, val focused: Boolean)
        val appWins = ArrayList<AppWin>(wins.size)
        val ownPkg = service.packageName
        for (w in wins) {
            try {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val wRoot = w.root
                val wPkg = try {
                    wRoot?.packageName?.toString()
                } finally {
                    wRoot?.safeRecycle()
                }
                if (wPkg == ownPkg) continue
                val rect = Rect()
                w.getBoundsInScreen(rect)
                if (rect.right <= rect.left || rect.bottom <= rect.top) continue
                appWins.add(
                    AppWin(
                        pkg = wPkg,
                        bounds = SnapshotBounds(rect.left, rect.top, rect.right, rect.bottom),
                        layer = w.layer,
                        focused = w.isFocused || w.isActive
                    )
                )
            } catch (_: Exception) {
            } finally {
                try {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        @Suppress("DEPRECATION")
                        w.recycle()
                    }
                } catch (_: Exception) {
                }
            }
        }
        val target = appWins.filter { it.pkg == targetPkg }
            .maxWithOrNull(compareBy<AppWin>({ it.focused }, { it.layer }))
            ?: return TargetWindowState(bounds = null, visible = false, focused = false, covered = false, isFloating = false)
        val higherRects = appWins.filter { it.pkg != targetPkg && it.layer > target.layer }.map { it.bounds }
        val covered = OverlayWindowSupport.isWindowCoveredByHigherApp(target.bounds, higherRects)
        val (screenW, screenH) = readDisplaySize(service)
        return TargetWindowState(
            bounds = target.bounds,
            visible = !covered,
            focused = target.focused,
            covered = covered,
            isFloating = PromptStyle.isFloatingWindow(target.bounds, screenW, screenH)
        )
    }

    private fun readApplicationWindowBounds(service: AccessibilityService, pkg: String?): SnapshotBounds? {
        val wins = try {
            service.windows
        } catch (_: Exception) {
            return null
        } ?: return null
        var best: SnapshotBounds? = null
        var bestActive = false
        for (w in wins) {
            try {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val wRoot = w.root
                val wPkg = try {
                    wRoot?.packageName?.toString()
                } finally {
                    wRoot?.safeRecycle()
                }
                if (!pkg.isNullOrBlank() && wPkg != null && wPkg != pkg) continue
                val rect = Rect()
                w.getBoundsInScreen(rect)
                if (rect.right <= rect.left || rect.bottom <= rect.top) continue
                val bounds = SnapshotBounds(rect.left, rect.top, rect.right, rect.bottom)
                val active = w.isActive || w.isFocused
                if (best == null || (active && !bestActive)) {
                    best = bounds
                    bestActive = active
                }
            } catch (_: Exception) {
            } finally {
                try {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        @Suppress("DEPRECATION")
                        w.recycle()
                    }
                } catch (_: Exception) {
                }
            }
        }
        return best
    }

    private fun readActiveRootInfo(service: AccessibilityService): Pair<String?, SnapshotBounds?> {
        val root = try {
            service.rootInActiveWindow
        } catch (_: Exception) {
            return null to null
        } ?: return null to null
        return try {
            val pkg = root.packageName?.toString()
            val rect = Rect()
            root.getBoundsInScreen(rect)
            val bounds = if (rect.right > rect.left && rect.bottom > rect.top) {
                SnapshotBounds(rect.left, rect.top, rect.right, rect.bottom)
            } else null
            pkg to bounds
        } catch (_: Exception) {
            null to null
        } finally {
            root.safeRecycle()
        }
    }

    @Suppress("DEPRECATION")
    internal fun readDisplaySize(service: AccessibilityService): Pair<Int, Int> = try {
        val wm = service.getSystemService(WindowManager::class.java)
        if (wm == null) {
            val dm = service.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    } catch (_: Exception) {
        val dm = service.resources.displayMetrics
        dm.widthPixels to dm.heightPixels
    }

    private fun expandNodeToComposer(
        target: AccessibilityNodeInfo,
        windowBounds: SnapshotBounds?,
        maxRowHeightPx: Int
    ): SnapshotBounds? {
        val entryRect = Rect()
        val entryBounds = try {
            target.getBoundsInScreen(entryRect)
            if (entryRect.right > entryRect.left && entryRect.bottom > entryRect.top) {
                SnapshotBounds(entryRect.left, entryRect.top, entryRect.right, entryRect.bottom)
            } else return null
        } catch (_: Exception) {
            return null
        }

        var best = entryBounds
        var current: AccessibilityNodeInfo = target
        var ownsCurrent = false
        try {
            for (hop in 0 until PromptStyle.MAX_COMPOSER_PARENT_HOPS) {
                val parent = try {
                    current.parent
                } catch (_: Exception) {
                    null
                } ?: break
                if (ownsCurrent) current.safeRecycle()
                current = parent
                ownsCurrent = true

                val pRect = Rect()
                val pBounds = try {
                    parent.getBoundsInScreen(pRect)
                    if (pRect.right > pRect.left && pRect.bottom > pRect.top) {
                        SnapshotBounds(pRect.left, pRect.top, pRect.right, pRect.bottom)
                    } else null
                } catch (_: Exception) {
                    null
                } ?: break

                if (PromptStyle.shouldExpandComposerParent(entryBounds, pBounds, windowBounds, maxRowHeightPx)) {
                    if ((pBounds.right - pBounds.left) >= (best.right - best.left)) {
                        best = pBounds
                    }
                } else {
                    break
                }
            }
        } finally {
            if (ownsCurrent) current.safeRecycle()
        }
        return best
    }

    private fun fmt(b: SnapshotBounds?): String =
        if (b == null) "null" else "[${b.left},${b.top},${b.right},${b.bottom}]"
}
