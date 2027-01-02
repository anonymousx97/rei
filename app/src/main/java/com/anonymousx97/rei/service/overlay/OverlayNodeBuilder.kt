package com.anonymousx97.rei.service.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.anonymousx97.rei.mem.MemStore
import com.anonymousx97.rei.service.PromptStyle
import com.anonymousx97.rei.service.dp

/**
 * Renders parsed [OverlayNode] trees into native Android `View`s with zero extra dependencies,
 * per-corner radii, custom colors, horizontal/vertical scrolling, grids, and instant selection
 * state toggling. Bitmaps are pre-decoded off-thread via [decodeBitmaps].
 */
internal object OverlayNodeBuilder {

    fun decodeBitmaps(memStore: MemStore, root: OverlayNode): Map<String, Bitmap> {
        val ids = LinkedHashSet<String>()
        OverlaySpecParser.collectMemIds(root, ids)
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, Bitmap>(ids.size)
        for (id in ids) {
            val bytes = memStore.get(id)?.bytes ?: continue
            val bmp = decodeDownsampled(bytes, OverlaySpecParser.MAX_IMAGE_PX) ?: continue
            out[id] = bmp
        }
        return out
    }

    private fun decodeDownsampled(bytes: ByteArray, maxPx: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    } catch (_: Exception) {
        null
    }

    class BuildSession(
        val context: Context,
        val pal: PromptStyle.Palette,
        val bitmaps: Map<String, Bitmap>,
        val paneWidthPx: Int,
        val onTap: (TapAction, nodeId: String?, selectedIds: List<String>) -> Unit
    ) {
        val density: Float = context.resources.displayMetrics.density.coerceAtLeast(0.5f)
        val selectedByGroup = HashMap<String, LinkedHashSet<String>>()
        private val viewStyler = HashMap<Pair<String, String>, (Boolean) -> Unit>()

        fun dp(v: Int): Int = context.dp(v)
        fun dpF(v: Float): Float = v * density

        fun registerSelectable(
            groupKey: String,
            itemId: String,
            initial: Boolean,
            applyVisual: (Boolean) -> Unit
        ) {
            val set = selectedByGroup.getOrPut(groupKey) { LinkedHashSet() }
            if (initial) set.add(itemId)
            viewStyler[groupKey to itemId] = applyVisual
            applyVisual(itemId in set)
        }

        fun toggleSelection(groupKey: String, selectMode: String, itemId: String) {
            val set = selectedByGroup.getOrPut(groupKey) { LinkedHashSet() }
            if (selectMode == "single") {
                val prev = set.toList()
                set.clear()
                prev.forEach { old -> viewStyler[groupKey to old]?.invoke(false) }
                set.add(itemId)
                viewStyler[groupKey to itemId]?.invoke(true)
            } else {
                val added = if (itemId in set) { set.remove(itemId); false } else { set.add(itemId); true }
                viewStyler[groupKey to itemId]?.invoke(added)
            }
        }

        fun allSelectedIds(): List<String> = selectedByGroup.values.flatten().distinct()
    }

    fun build(
        context: Context,
        root: OverlayNode,
        paneWidthPx: Int,
        bitmaps: Map<String, Bitmap>,
        onTap: (TapAction, nodeId: String?, selectedIds: List<String>) -> Unit
    ): View {
        val session = BuildSession(context, PromptStyle.palette(context), bitmaps, paneWidthPx, onTap)
        return buildNode(session, root, parentIsRow = false, groupKey = null, selectMode = "none")
    }

    private fun buildNode(
        s: BuildSession,
        node: OverlayNode,
        parentIsRow: Boolean,
        groupKey: String?,
        selectMode: String
    ): View {
        val myGroup = if (node.selectMode != "none") node.id ?: "group_${node.hashCode()}" else groupKey
        val mySelect = if (node.selectMode != "none") node.selectMode else selectMode

        val view: View = when (node.type) {
            "row" -> buildLinear(s, node, horizontal = true, myGroup, mySelect)
            "column" -> buildLinear(s, node, horizontal = false, myGroup, mySelect)
            "box" -> FrameLayout(s.context).apply {
                for (child in node.children) {
                    val cv = buildNode(s, child, parentIsRow = false, groupKey = myGroup, selectMode = mySelect)
                    addView(cv, frameParams(s, child))
                }
            }
            "scroll" -> buildScroll(s, node, myGroup, mySelect)
            "grid" -> buildGrid(s, node, myGroup, mySelect)
            "text" -> buildText(s, node)
            "image" -> buildImage(s, node)
            "button" -> buildButton(s, node)
            "progress" -> buildProgress(s, node)
            "divider" -> View(s.context).apply {
                val color = OverlaySpecParser.resolveColor(node.style.bg, s.pal, s.pal.outline)
                setBackgroundColor(color)
            }
            else -> View(s.context) // spacer
        }

        applyBoxStyle(s, view, node, isSelected = false)
        view.alpha = node.style.alpha

        val effectiveGroup = if (node.selectable && myGroup != null && node.id != null) myGroup else null
        val applyHighlight: (Boolean) -> Unit = { selected ->
            applyBoxStyle(s, view, node, isSelected = selected)
        }
        if (effectiveGroup != null && node.id != null) {
            s.registerSelectable(effectiveGroup, node.id, node.selected, applyHighlight)
        }

        val hasTap = node.onTap != null && !node.disabled
        if ((hasTap || effectiveGroup != null) && !node.disabled) {
            val rippleColor = ColorStateList.valueOf(s.pal.ripple)
            view.background = RippleDrawable(rippleColor, view.background, null)
            view.isClickable = true
            view.isFocusable = false
            view.setOnClickListener {
                if (effectiveGroup != null && node.id != null) {
                    s.toggleSelection(effectiveGroup, mySelect, node.id)
                }
                val action = node.onTap
                if (action != null) {
                    val ids = effectiveGroup?.let { s.selectedByGroup[it]?.toList() } ?: s.allSelectedIds()
                    s.onTap(action, node.id, ids)
                }
            }
        }
        if (node.type == "spacer") {
            view.layoutParams = linearParams(s, node, parentIsRow, defaultDp = node.gapDp.coerceAtLeast(8))
        }
        return view
    }

    private fun buildLinear(
        s: BuildSession,
        node: OverlayNode,
        horizontal: Boolean,
        groupKey: String?,
        selectMode: String
    ): LinearLayout = LinearLayout(s.context).apply {
        orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = resolveGravity(node.align, node.justify, horizontal)
        val gapPx = s.dp(node.gapDp)
        node.children.forEachIndexed { idx, child ->
            val cv = buildNode(s, child, parentIsRow = horizontal, groupKey = groupKey, selectMode = selectMode)
            val lp = linearParams(s, child, horizontal)
            if (idx > 0 && gapPx > 0) {
                if (horizontal) lp.marginStart = gapPx else lp.topMargin = gapPx
            }
            addView(cv, lp)
        }
    }

    private fun buildGrid(
        s: BuildSession,
        node: OverlayNode,
        groupKey: String?,
        selectMode: String
    ): LinearLayout = LinearLayout(s.context).apply {
        orientation = LinearLayout.VERTICAL
        val cols = node.columns
        val gapPx = s.dp(node.gapDp)
        node.children.chunked(cols).forEachIndexed { rowIdx, rowItems ->
            val row = LinearLayout(s.context).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEachIndexed { colIdx, child ->
                val cv = buildNode(s, child, parentIsRow = true, groupKey = groupKey, selectMode = selectMode)
                val lp = LinearLayout.LayoutParams(0, resolveDim(s, child.style.height, s.paneWidthPx), 1f)
                if (colIdx > 0 && gapPx > 0) lp.marginStart = gapPx
                child.style.margin?.let { m -> lp.setMargins(s.dp(m.left), s.dp(m.top), s.dp(m.right), s.dp(m.bottom)) }
                row.addView(cv, lp)
            }
            repeat(cols - rowItems.size) {
                row.addView(View(s.context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                    if (gapPx > 0) marginStart = gapPx
                })
            }
            val rowLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (rowIdx > 0 && gapPx > 0) rowLp.topMargin = gapPx
            addView(row, rowLp)
        }
    }

    private fun buildScroll(
        s: BuildSession,
        node: OverlayNode,
        groupKey: String?,
        selectMode: String
    ): View {
        val child = node.children.firstOrNull() ?: return View(s.context)
        val inner = buildNode(s, child, parentIsRow = false, groupKey = groupKey, selectMode = selectMode)
        return if (node.axis == "horizontal") {
            HorizontalScrollView(s.context).apply {
                isHorizontalScrollBarEnabled = false
                addView(inner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        } else {
            ScrollView(s.context).apply {
                isVerticalScrollBarEnabled = false
                addView(inner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
    }

    private fun buildText(s: BuildSession, node: OverlayNode): TextView = TextView(s.context).apply {
        text = node.text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, node.textSizeSp)
        setTextColor(OverlaySpecParser.resolveColor(node.textColor, s.pal, s.pal.onSurface))
        val tf = when {
            node.bold && node.italic -> Typeface.BOLD_ITALIC
            node.bold -> Typeface.BOLD
            node.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        setTypeface(null, tf)
        gravity = when (node.align) {
            "center" -> Gravity.CENTER_HORIZONTAL
            "end", "right" -> Gravity.END
            else -> Gravity.START
        }
        if (node.maxLines > 0) {
            maxLines = node.maxLines
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    private fun buildImage(s: BuildSession, node: OverlayNode): ImageView = ImageView(s.context).apply {
        s.bitmaps[node.memId]?.let { setImageBitmap(it) }
        scaleType = if (node.scaleType == "fit") ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        clipToOutline = node.style.radius != null
    }

    private fun buildButton(s: BuildSession, node: OverlayNode): TextView = TextView(s.context).apply {
        text = node.text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, node.textSizeSp.coerceAtLeast(12f))
        gravity = Gravity.CENTER
        minHeight = s.dp(36)
        setTypeface(null, if (node.buttonStyle == "filled") Typeface.BOLD else Typeface.NORMAL)
        val (defBg, defFg) = when (node.buttonStyle) {
            "filled" -> s.pal.primary to s.pal.onPrimary
            "outlined", "text" -> Color.TRANSPARENT to s.pal.onSurface
            else -> s.pal.surfaceVariant to s.pal.onSurface
        }
        setTextColor(OverlaySpecParser.resolveColor(node.textColor, s.pal, defFg))
        val pad = node.style.padding ?: BoxEdges(14, 8, 14, 8)
        setPadding(s.dp(pad.left), s.dp(pad.top), s.dp(pad.right), s.dp(pad.bottom))
        val bgColor = OverlaySpecParser.resolveColor(node.style.bg, s.pal, defBg)
        val strokeColor = OverlaySpecParser.resolveColor(
            node.style.borderColor,
            s.pal,
            if (node.buttonStyle == "outlined") s.pal.outline else Color.TRANSPARENT
        )
        val strokePx = if (node.style.borderWidthDp > 0f) s.dpF(node.style.borderWidthDp).toInt()
        else if (node.buttonStyle == "outlined") s.dp(1) else 0
        background = GradientDrawable().apply {
            setColor(bgColor)
            val rad = node.style.radius ?: CornerRadii(999f, 999f, 999f, 999f)
            cornerRadii = rad.toFloatArray(s.density)
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }
    }

    private fun buildProgress(s: BuildSession, node: OverlayNode): ProgressBar {
        val fg = OverlaySpecParser.resolveColor(node.progressColor, s.pal, s.pal.primary)
        val bg = OverlaySpecParser.resolveColor(node.trackColor, s.pal, 0x40FFFFFF)
        val det = node.progressTotal.isFinite() && node.progressCurrent.isFinite() && node.progressTotal > 0.0
        return if (!det) {
            ProgressBar(s.context, null, android.R.attr.progressBarStyleSmall).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(fg)
            }
        } else {
            val frac = (node.progressCurrent / node.progressTotal).coerceIn(0.0, 1.0)
            ProgressBar(s.context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = false
                max = 1000
                progress = (frac * 1000).toInt()
                val track = GradientDrawable().apply { setColor(bg); cornerRadius = s.dpF(999f) }
                val fill = ClipDrawable(
                    GradientDrawable().apply { setColor(fg); cornerRadius = s.dpF(999f) },
                    Gravity.START, ClipDrawable.HORIZONTAL
                )
                progressDrawable = LayerDrawable(arrayOf(track, fill)).apply {
                    setId(0, android.R.id.background)
                    setId(1, android.R.id.progress)
                }
            }
        }
    }

    private fun applyBoxStyle(s: BuildSession, view: View, node: OverlayNode, isSelected: Boolean) {
        if (node.type != "button" && node.type != "divider") {
            val bgToken = if (isSelected && node.style.selectedBg != null) node.style.selectedBg else node.style.bg
            val borderToken = if (isSelected) node.style.selectedBorderColor ?: "primary" else node.style.borderColor
            val strokePx = when {
                isSelected -> maxOf(s.dp(2), s.dpF(node.style.borderWidthDp).toInt())
                node.style.borderWidthDp > 0f -> s.dpF(node.style.borderWidthDp).toInt()
                else -> 0
            }
            if (bgToken != null || node.style.radius != null || strokePx > 0) {
                view.background = GradientDrawable().apply {
                    setColor(OverlaySpecParser.resolveColor(bgToken, s.pal, Color.TRANSPARENT))
                    node.style.radius?.let { cornerRadii = it.toFloatArray(s.density) }
                    if (strokePx > 0) {
                        setStroke(strokePx, OverlaySpecParser.resolveColor(borderToken, s.pal, s.pal.outline))
                    }
                }
            }
            node.style.padding?.let { p -> view.setPadding(s.dp(p.left), s.dp(p.top), s.dp(p.right), s.dp(p.bottom)) }
        }
    }

    private fun linearParams(
        s: BuildSession,
        node: OverlayNode,
        parentIsRow: Boolean,
        defaultDp: Int? = null
    ): LinearLayout.LayoutParams {
        val w = if (node.style.weight > 0f && parentIsRow) 0
        else if (defaultDp != null && parentIsRow) s.dp(defaultDp)
        else resolveDim(s, node.style.width, s.paneWidthPx)
        val h = if (node.style.weight > 0f && !parentIsRow) 0
        else if (defaultDp != null && !parentIsRow) s.dp(defaultDp)
        else if (node.type == "divider" && !parentIsRow && node.style.height is DimSpec.Wrap) s.dp(1)
        else resolveDim(s, node.style.height, s.paneWidthPx)
        return LinearLayout.LayoutParams(w, h, node.style.weight).apply {
            node.style.margin?.let { m -> setMargins(s.dp(m.left), s.dp(m.top), s.dp(m.right), s.dp(m.bottom)) }
        }
    }

    private fun frameParams(s: BuildSession, node: OverlayNode): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(
            resolveDim(s, node.style.width, s.paneWidthPx),
            resolveDim(s, node.style.height, s.paneWidthPx)
        ).apply {
            node.style.margin?.let { m -> setMargins(s.dp(m.left), s.dp(m.top), s.dp(m.right), s.dp(m.bottom)) }
            gravity = resolveGravity(node.align, node.justify, horizontal = true)
        }

    private fun resolveDim(s: BuildSession, dim: DimSpec, containerW: Int): Int = when (dim) {
        DimSpec.Wrap -> ViewGroup.LayoutParams.WRAP_CONTENT
        DimSpec.Match -> ViewGroup.LayoutParams.MATCH_PARENT
        is DimSpec.Dp -> s.dp(dim.value)
        is DimSpec.Fraction -> (containerW * dim.value).toInt().coerceAtLeast(1)
    }

    private fun resolveGravity(align: String, justify: String, horizontal: Boolean): Int {
        val h = when (if (horizontal) justify else align) {
            "center" -> Gravity.CENTER_HORIZONTAL
            "end", "right" -> Gravity.END
            else -> Gravity.START
        }
        val v = when (if (horizontal) align else justify) {
            "center" -> Gravity.CENTER_VERTICAL
            "end", "bottom" -> Gravity.BOTTOM
            else -> Gravity.TOP
        }
        return h or v
    }
}
