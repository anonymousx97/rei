package com.anonymousx97.rei.service.overlay

import android.graphics.Color
import com.anonymousx97.rei.service.OverlayHAlign
import com.anonymousx97.rei.service.OverlayPlacement
import com.anonymousx97.rei.service.OverlayVAlign
import com.anonymousx97.rei.service.PromptStyle
import org.json.JSONArray
import org.json.JSONObject

internal data class CornerRadii(val tl: Float, val tr: Float, val br: Float, val bl: Float) {
    fun toFloatArray(scale: Float): FloatArray = floatArrayOf(
        tl * scale, tl * scale,
        tr * scale, tr * scale,
        br * scale, br * scale,
        bl * scale, bl * scale
    )
}

internal data class BoxEdges(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal sealed class DimSpec {
    data object Wrap : DimSpec()
    data object Match : DimSpec()
    data class Dp(val value: Int) : DimSpec()
    data class Fraction(val value: Float) : DimSpec()
}

internal sealed class TapAction {
    data object Dismiss : TapAction()
    data class CommitMedia(
        val memId: String,
        val mimeType: String,
        val description: String?,
        val dismiss: Boolean
    ) : TapAction()
    data class CopyText(val text: String, val dismiss: Boolean) : TapAction()
    data class InsertText(val text: String, val dismiss: Boolean) : TapAction()
    data class ShowToast(val text: String) : TapAction()
    data class PythonCallback(val actionId: String, val dismiss: Boolean) : TapAction()
}

internal data class NodeStyle(
    val bg: String? = null,
    val radius: CornerRadii? = null,
    val borderColor: String? = null,
    val borderWidthDp: Float = 0f,
    val padding: BoxEdges? = null,
    val margin: BoxEdges? = null,
    val width: DimSpec = DimSpec.Wrap,
    val height: DimSpec = DimSpec.Wrap,
    val weight: Float = 0f,
    val alpha: Float = 1f,
    val selectedBg: String? = null,
    val selectedBorderColor: String? = null
)

internal data class OverlayNode(
    val type: String,
    val id: String? = null,
    val style: NodeStyle = NodeStyle(),
    val text: String = "",
    val textSizeSp: Float = 14f,
    val textColor: String? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val maxLines: Int = 0,
    val align: String = "start",
    val justify: String = "start",
    val gapDp: Int = 0,
    val columns: Int = 3,
    val axis: String = "vertical",
    val memId: String = "",
    val scaleType: String = "crop",
    val buttonStyle: String = "tonal",
    val disabled: Boolean = false,
    val progressCurrent: Double = -1.0,
    val progressTotal: Double = -1.0,
    val progressColor: String? = null,
    val trackColor: String? = null,
    val selectMode: String = "none",
    val selectable: Boolean = false,
    val selected: Boolean = false,
    val onTap: TapAction? = null,
    val children: List<OverlayNode> = emptyList()
)

internal data class OverlaySpec(
    val id: String,
    val durationMs: Long,
    val persist: Boolean,
    val touchable: Boolean,
    val placement: OverlayPlacement,
    val widthSpec: DimSpec,
    val maxHeightDp: Int,
    val fallbackToast: String?,
    val root: OverlayNode
)

/**
 * Bounded, dependency-free parser for HTML-like plugin overlay specs and presets.
 * Supports full `#RRGGBB`/`#AARRGGBB` hex colors plus semantic [PromptStyle.Palette] tokens.
 */
internal object OverlaySpecParser {
    const val MAX_OVERLAYS = 3
    const val MAX_NODES = 128
    const val MAX_DEPTH = 10
    const val MAX_TEXT_CHARS = 2_000
    const val MAX_DURATION_MS = 120_000L
    const val MAX_ID_CHARS = 64
    const val MAX_IMAGE_PX = 768

    private val ALLOWED_TYPES = setOf(
        "row", "column", "box", "scroll", "grid",
        "text", "image", "button", "progress", "spacer", "divider"
    )

    fun parse(rawJson: String): OverlaySpec? {
        val obj = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return null
        }
        val id = obj.optString("id", "").trim().take(MAX_ID_CHARS)
        if (id.isEmpty()) return null

        val durationMs = obj.optLong("duration_ms", 0L).coerceIn(0L, MAX_DURATION_MS)
        val persist = obj.optBoolean("persist", false)
        val touchable = obj.optBoolean("touchable", true)
        val fallbackToast = obj.optString("fallback_toast", "").trim().take(200).ifEmpty { null }

        val anchorObj = obj.optJSONObject("anchor")
        val vAlign = when (anchorObj?.optString("v", "top")?.lowercase()) {
            "center" -> OverlayVAlign.CENTER
            "bottom" -> OverlayVAlign.BOTTOM
            else -> OverlayVAlign.TOP
        }
        val hAlign = when (anchorObj?.optString("h", "center")?.lowercase()) {
            "start", "left" -> OverlayHAlign.START
            "end", "right" -> OverlayHAlign.END
            else -> OverlayHAlign.CENTER
        }
        val placement = OverlayPlacement(
            vAlign = vAlign,
            hAlign = hAlign,
            offsetXDp = anchorObj?.optInt("dx", 0)?.coerceIn(-400, 400) ?: 0,
            offsetYDp = anchorObj?.optInt("dy", 0)?.coerceIn(-600, 600) ?: 0
        )
        val widthSpec = parseDim(anchorObj?.opt("width")) ?: DimSpec.Wrap
        val maxHeightDp = anchorObj?.optInt("max_height_dp", 420)?.coerceIn(48, 900) ?: 420

        val counter = IntArray(1)
        val rootObj = obj.optJSONObject("root")
        val presetName = obj.optString("preset", "").trim().lowercase()
        val rawRoot = when {
            rootObj != null -> parseNode(rootObj, depth = 0, counter = counter)
            presetName.isNotEmpty() -> buildPresetNode(presetName, obj, counter)
            else -> return null
        } ?: return null

        val cardStyleObj = obj.optJSONObject("style")
        val mergedRoot = if (cardStyleObj != null) {
            rawRoot.copy(style = parseNodeStyle(cardStyleObj, fallback = rawRoot.style))
        } else {
            rawRoot
        }

        return OverlaySpec(
            id = id,
            durationMs = durationMs,
            persist = persist,
            touchable = touchable,
            placement = placement,
            widthSpec = widthSpec,
            maxHeightDp = maxHeightDp,
            fallbackToast = fallbackToast,
            root = mergedRoot
        )
    }

    fun resolveColor(raw: String?, pal: PromptStyle.Palette, fallback: Int): Int {
        val token = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return fallback
        return when (token) {
            "transparent" -> Color.TRANSPARENT
            "white" -> Color.WHITE
            "black" -> Color.BLACK
            "primary" -> pal.primary
            "on_primary" -> pal.onPrimary
            "surface" -> pal.surface
            "surface_variant" -> pal.surfaceVariant
            "card" -> pal.overlayCardBg
            "sheet" -> pal.sheetBg
            "on_surface" -> pal.onSurface
            "on_surface_variant" -> pal.onSurfaceVariant
            "secondary" -> pal.secondary
            "outline" -> pal.outline
            else -> try {
                Color.parseColor(raw.trim())
            } catch (_: Exception) {
                fallback
            }
        }
    }

    fun collectMemIds(node: OverlayNode, out: MutableSet<String>) {
        if (node.type == "image" && node.memId.isNotEmpty()) out.add(node.memId)
        for (child in node.children) collectMemIds(child, out)
    }

    private fun parseNode(obj: JSONObject, depth: Int, counter: IntArray): OverlayNode? {
        if (depth > MAX_DEPTH || counter[0] >= MAX_NODES) return null
        val type = obj.optString("type", "").trim().lowercase()
        if (type !in ALLOWED_TYPES) return null
        counter[0]++

        val children = ArrayList<OverlayNode>()
        obj.optJSONArray("children")?.let { arr ->
            for (i in 0 until arr.length()) {
                if (counter[0] >= MAX_NODES) break
                val childObj = arr.optJSONObject(i) ?: continue
                parseNode(childObj, depth + 1, counter)?.let { children.add(it) }
            }
        }

        val selectMode = when (obj.optString("select_mode", "none").lowercase()) {
            "single" -> "single"
            "multi" -> "multi"
            else -> "none"
        }
        return OverlayNode(
            type = type,
            id = obj.optString("id", "").trim().take(MAX_ID_CHARS).ifEmpty { null },
            style = parseNodeStyle(obj),
            text = obj.optString("text", "").take(MAX_TEXT_CHARS),
            textSizeSp = obj.optDouble("size", 14.0).toFloat().coerceIn(8f, 48f),
            textColor = obj.optString("color", "").trim().ifEmpty { null },
            bold = obj.optBoolean("bold", false),
            italic = obj.optBoolean("italic", false),
            maxLines = obj.optInt("max_lines", 0).coerceIn(0, 50),
            align = obj.optString("align", "start").lowercase(),
            justify = obj.optString("justify", "start").lowercase(),
            gapDp = obj.optInt("gap", 0).coerceIn(0, 64),
            columns = obj.optInt("columns", 3).coerceIn(2, 6),
            axis = if (obj.optString("axis", "vertical").lowercase() == "horizontal") "horizontal" else "vertical",
            memId = obj.optString("mem_id", "").trim().take(128),
            scaleType = if (obj.optString("scale", "crop").lowercase() == "fit") "fit" else "crop",
            buttonStyle = obj.optString("style", "tonal").lowercase().takeIf {
                obj.opt("style") is String
            } ?: "tonal",
            disabled = obj.optBoolean("disabled", false),
            progressCurrent = obj.optDouble("current", -1.0),
            progressTotal = obj.optDouble("total", -1.0),
            progressColor = obj.optString("progress_color", "").trim().ifEmpty { null },
            trackColor = obj.optString("track_color", "").trim().ifEmpty { null },
            selectMode = selectMode,
            selectable = obj.optBoolean("selectable", false),
            selected = obj.optBoolean("selected", false),
            onTap = parseTapAction(obj.opt("on_tap")),
            children = children
        )
    }

    private fun parseNodeStyle(obj: JSONObject, fallback: NodeStyle = NodeStyle()): NodeStyle = NodeStyle(
        bg = obj.optString("bg", "").trim().ifEmpty { fallback.bg },
        radius = parseRadii(obj.opt("radius")) ?: fallback.radius,
        borderColor = obj.optString("border_color", "").trim().ifEmpty { fallback.borderColor },
        borderWidthDp = if (obj.has("border_width")) obj.optDouble("border_width", 0.0).toFloat().coerceIn(0f, 8f) else fallback.borderWidthDp,
        padding = parseEdges(obj.opt("padding")) ?: fallback.padding,
        margin = parseEdges(obj.opt("margin")) ?: fallback.margin,
        width = parseDim(obj.opt("width")) ?: fallback.width,
        height = parseDim(obj.opt("height")) ?: fallback.height,
        weight = if (obj.has("weight")) obj.optDouble("weight", 0.0).toFloat().coerceIn(0f, 10f) else fallback.weight,
        alpha = if (obj.has("alpha")) obj.optDouble("alpha", 1.0).toFloat().coerceIn(0f, 1f) else fallback.alpha,
        selectedBg = obj.optString("selected_bg", "").trim().ifEmpty { fallback.selectedBg },
        selectedBorderColor = obj.optString("selected_border_color", "").trim().ifEmpty { fallback.selectedBorderColor }
    )

    private fun parseTapAction(raw: Any?): TapAction? = when (raw) {
        is String -> when (val s = raw.trim()) {
            "" -> null
            "__dismiss__", "dismiss" -> TapAction.Dismiss
            else -> TapAction.PythonCallback(actionId = s.take(MAX_ID_CHARS), dismiss = false)
        }
        is JSONObject -> when (raw.optString("action", "").trim().lowercase()) {
            "dismiss" -> TapAction.Dismiss
            "commit_media" -> raw.optString("mem_id", "").trim().takeIf { it.isNotEmpty() }?.let { memId ->
                TapAction.CommitMedia(
                    memId = memId,
                    mimeType = raw.optString("mime_type", "image/gif").trim().ifEmpty { "image/gif" },
                    description = raw.optString("description", "").trim().ifEmpty { null },
                    dismiss = raw.optBoolean("dismiss", true)
                )
            }
            "copy_text" -> TapAction.CopyText(
                text = raw.optString("text", "").take(MAX_TEXT_CHARS),
                dismiss = raw.optBoolean("dismiss", false)
            )
            "insert_text" -> TapAction.InsertText(
                text = raw.optString("text", "").take(MAX_TEXT_CHARS),
                dismiss = raw.optBoolean("dismiss", true)
            )
            "toast" -> TapAction.ShowToast(text = raw.optString("text", "").take(200))
            "py" -> raw.optString("id", "").trim().takeIf { it.isNotEmpty() }?.let { aid ->
                TapAction.PythonCallback(
                    actionId = aid.take(MAX_ID_CHARS),
                    dismiss = raw.optBoolean("dismiss", false)
                )
            }
            else -> null
        }
        else -> null
    }

    private fun parseDim(raw: Any?): DimSpec? = when (raw) {
        is String -> when (val s = raw.trim().lowercase()) {
            "wrap" -> DimSpec.Wrap
            "match", "full" -> DimSpec.Match
            else -> s.toFloatOrNull()?.let { f -> if (f in 0f..1f && '.' in s) DimSpec.Fraction(f) else DimSpec.Dp(f.toInt().coerceIn(0, 1200)) }
        }
        is Number -> {
            val d = raw.toDouble()
            if (d > 0.0 && d < 1.0) DimSpec.Fraction(d.toFloat()) else DimSpec.Dp(d.toInt().coerceIn(0, 1200))
        }
        else -> null
    }

    private fun parseRadii(raw: Any?): CornerRadii? = when (raw) {
        is Number -> raw.toFloat().coerceIn(0f, 999f).let { CornerRadii(it, it, it, it) }
        is JSONArray -> if (raw.length() >= 4) {
            CornerRadii(
                raw.optDouble(0, 0.0).toFloat().coerceIn(0f, 999f),
                raw.optDouble(1, 0.0).toFloat().coerceIn(0f, 999f),
                raw.optDouble(2, 0.0).toFloat().coerceIn(0f, 999f),
                raw.optDouble(3, 0.0).toFloat().coerceIn(0f, 999f)
            )
        } else null
        else -> null
    }

    private fun parseEdges(raw: Any?): BoxEdges? = when (raw) {
        is Number -> raw.toInt().coerceIn(0, 64).let { BoxEdges(it, it, it, it) }
        is JSONArray -> when {
            raw.length() >= 4 -> BoxEdges(
                raw.optInt(0, 0).coerceIn(0, 64),
                raw.optInt(1, 0).coerceIn(0, 64),
                raw.optInt(2, 0).coerceIn(0, 64),
                raw.optInt(3, 0).coerceIn(0, 64)
            )
            raw.length() == 2 -> {
                val h = raw.optInt(0, 0).coerceIn(0, 64)
                val v = raw.optInt(1, 0).coerceIn(0, 64)
                BoxEdges(h, v, h, v)
            }
            else -> null
        }
        else -> null
    }

    private fun buildPresetNode(name: String, obj: JSONObject, counter: IntArray): OverlayNode? {
        val title = obj.optString("title", "").take(120)
        val body = obj.optString("body", "").take(MAX_TEXT_CHARS)
        val buttons = obj.optJSONArray("buttons") ?: JSONArray()
        val items = obj.optJSONArray("items") ?: JSONArray()
        val built = JSONObject().apply {
            when (name) {
                "pill" -> {
                    put("type", "row")
                    put("bg", "card")
                    put("radius", 999)
                    put("padding", JSONArray(listOf(12, 8, 12, 8)))
                    put("gap", 8)
                    put("align", "center")
                    put("children", JSONArray().apply {
                        if (obj.optBoolean("spinner", true)) {
                            put(JSONObject().put("type", "progress").put("width", 14).put("height", 14))
                        }
                        put(JSONObject().put("type", "text").put("text", body.ifEmpty { title }).put("size", 12).put("color", "on_surface"))
                    })
                }
                "banner" -> {
                    put("type", "row")
                    put("bg", "card")
                    put("radius", 16)
                    put("border_color", "outline")
                    put("border_width", 1)
                    put("padding", 12)
                    put("gap", 10)
                    put("align", "center")
                    put("children", JSONArray().apply {
                        put(JSONObject().put("type", "text").put("text", body.ifEmpty { title }).put("weight", 1).put("size", 13).put("color", "on_surface"))
                        if (buttons.length() > 0) put(buttons.optJSONObject(0) ?: JSONObject())
                    })
                }
                else -> {
                    val isRowPicker = name == "picker_row"
                    val isGridPicker = name == "picker_grid"
                    put("type", "column")
                    put("bg", "card")
                    put("radius", 20)
                    put("border_color", "outline")
                    put("border_width", 1)
                    put("padding", 14)
                    put("gap", 10)
                    val ch = JSONArray()
                    if (title.isNotEmpty()) {
                        ch.put(JSONObject().put("type", "text").put("text", title).put("size", 15).put("bold", true).put("color", "on_surface"))
                    }
                    if (body.isNotEmpty()) {
                        ch.put(JSONObject().put("type", "text").put("text", body).put("size", 13).put("color", "on_surface_variant"))
                    }
                    if ((isRowPicker || isGridPicker) && items.length() > 0) {
                        val container = JSONObject().apply {
                            put("type", if (isRowPicker) "row" else "grid")
                            put("gap", 8)
                            put("columns", obj.optInt("columns", 3))
                            put("select_mode", obj.optString("select_mode", "none"))
                            put("children", items)
                        }
                        ch.put(JSONObject().put("type", "scroll").put("axis", if (isRowPicker) "horizontal" else "vertical").put("children", JSONArray().put(container)))
                    }
                    if (buttons.length() > 0) {
                        ch.put(JSONObject().put("type", "row").put("gap", 8).put("justify", "end").put("children", buttons))
                    }
                    put("children", ch)
                }
            }
        }
        return parseNode(built, depth = 0, counter = counter)
    }
}
