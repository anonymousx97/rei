package com.anonymousx97.rei.service

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.anonymousx97.rei.ReiApp
import org.json.JSONObject

/**
 * Generic JSON-driven multi-layer `Canvas` renderer (`minSdk = 24`, zero extra dependencies).
 *
 * Lets Python scripts define exact bounds, images, gradients/vignettes, rects, text (with
 * bottom/top anchoring and wrapping), and progress bars on the fly without APK rebuilds.
 */
internal object CardLayerRenderer {
    private const val MAX_DIM = 1536
    private const val MIN_DIM = 64
    private const val MAX_LAYERS = 32
    private const val DEFAULT_FALLBACK_COLOR = 0xFF141820.toInt()

    fun render(
        app: ReiApp,
        moduleId: String?,
        spec: JSONObject
    ): Pair<JSONObject?, String?> {
        val width = spec.optInt("width", 512).coerceIn(MIN_DIM, MAX_DIM)
        val height = spec.optInt("height", 512).coerceIn(MIN_DIM, MAX_DIM)
        val radius = spec.optDouble("radius", 0.0).toFloat().coerceIn(0f, minOf(width, height) / 2f)
        val quality = spec.optInt("quality", 85).coerceIn(30, 95)
        val maxBytes = spec.optInt("max_bytes", 0).coerceAtLeast(0)
        val outputFormat = CardRenderer.resolveOutputFormat(spec.optString("format", "webp"))
        val displayName = spec.optString("display_name", outputFormat.defaultName).ifBlank { outputFormat.defaultName }.take(64)
        val mimeType = spec.optString("mime_type", outputFormat.defaultMime).trim().ifBlank { outputFormat.defaultMime }.take(128)
        val layers = spec.optJSONArray("layers") ?: return null to "invalid_args"

        val bitmapCache = HashMap<String, Bitmap?>()
        fun getBitmap(memId: String): Bitmap? {
            if (memId.isBlank()) return null
            if (bitmapCache.containsKey(memId)) return bitmapCache[memId]
            val bmp = CardRenderer.decodeMemBitmap(app, memId)
            bitmapCache[memId] = bmp
            return bmp
        }

        val domBmp = getBitmap(spec.optString("dominant_from", ""))
        val domColor = domBmp?.let(::sampleDominantColor) ?: 0xFF283244.toInt()
        val domDark = darkenColor(domColor, 0.28f)

        var outBmp: Bitmap? = null
        return try {
            outBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(outBmp)
            val fullRect = RectF(0f, 0f, width.toFloat(), height.toFloat())
            val bgColorRaw = spec.optString("bg", "")
            canvas.save()
            if (radius > 0f) {
                val clip = Path().apply { addRoundRect(fullRect, radius, radius, Path.Direction.CW) }
                canvas.clipPath(clip)
            }
            if (bgColorRaw.isNotBlank()) {
                canvas.drawRect(fullRect, Paint().apply { color = resolveColor(bgColorRaw, domColor, domDark, DEFAULT_FALLBACK_COLOR) })
            }

            val count = layers.length().coerceAtMost(MAX_LAYERS)
            for (i in 0 until count) {
                val layer = layers.optJSONObject(i) ?: continue
                when (layer.optString("type", "").lowercase()) {
                    "rect" -> drawRectLayer(canvas, layer, domColor, domDark)
                    "image" -> drawImageLayer(canvas, layer, ::getBitmap)
                    "gradient" -> drawGradientLayer(canvas, layer, width.toFloat(), height.toFloat(), domColor, domDark)
                    "text" -> drawTextLayer(canvas, layer, domColor, domDark)
                    "pill" -> drawPillLayer(canvas, layer, domColor, domDark)
                    "progress" -> drawProgressLayer(canvas, layer, domColor, domDark)
                }
            }

            canvas.restore()
            val strokeColor = spec.optString("stroke", "")
            if (strokeColor.isNotBlank()) {
                val sw = spec.optDouble("stroke_w", 2.0).toFloat().coerceAtLeast(1f)
                val half = sw / 2f
                canvas.drawRoundRect(
                    RectF(half, half, width - half, height - half),
                    radius, radius,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = sw
                        color = resolveColor(strokeColor, domColor, domDark, 0x26FFFFFF)
                    }
                )
            }

            CardRenderer.compressAndStore(
                app = app,
                moduleId = moduleId,
                bitmap = outBmp,
                outputFormat = outputFormat,
                quality = quality,
                mimeType = mimeType,
                displayName = displayName,
                maxBytes = maxBytes
            )
        } catch (_: Exception) {
            null to "action_failed"
        } finally {
            outBmp?.recycle()
            bitmapCache.values.forEach { it?.recycle() }
        }
    }

    private fun drawRectLayer(canvas: Canvas, layer: JSONObject, dom: Int, domDark: Int) {
        val rect = readRect(layer)
        val r = layer.optDouble("radius", 0.0).toFloat().coerceAtLeast(0f)
        val fill = layer.optString("color", "")
        if (fill.isNotBlank()) {
            canvas.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = resolveColor(fill, dom, domDark, DEFAULT_FALLBACK_COLOR)
            })
        }
        val stroke = layer.optString("stroke", "")
        if (stroke.isNotBlank()) {
            canvas.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = layer.optDouble("stroke_w", 1.5).toFloat().coerceAtLeast(1f)
                color = resolveColor(stroke, dom, domDark, 0x33FFFFFF)
            })
        }
    }

    private fun drawImageLayer(canvas: Canvas, layer: JSONObject, getBitmap: (String) -> Bitmap?) {
        val bmp = getBitmap(layer.optString("mem_id", "")) ?: return
        val rect = readRect(layer)
        val r = layer.optDouble("radius", 0.0).toFloat().coerceAtLeast(0f)
        val alpha = (layer.optDouble("alpha", 1.0).coerceIn(0.0, 1.0) * 255).toInt()
        val drawBmp = if (layer.optBoolean("blur", false)) {
            Bitmap.createScaledBitmap(bmp, 20, 20, true)
        } else bmp
        try {
            canvas.save()
            if (r > 0f) {
                canvas.clipPath(Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) })
            }
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { this.alpha = alpha }
            if (layer.optString("scale", "cover").equals("contain", ignoreCase = true)) {
                canvas.drawBitmap(drawBmp, null, rect, paint)
            } else {
                CardRenderer.drawCenterCrop(canvas, drawBmp, rect, paint)
            }
            canvas.restore()
        } finally {
            if (drawBmp !== bmp) drawBmp.recycle()
        }
    }

    private fun drawGradientLayer(
        canvas: Canvas,
        layer: JSONObject,
        defaultW: Float,
        defaultH: Float,
        dom: Int,
        domDark: Int
    ) {
        val x = layer.optDouble("x", 0.0).toFloat()
        val y = layer.optDouble("y", 0.0).toFloat()
        val w = layer.optDouble("w", defaultW.toDouble()).toFloat()
        val h = layer.optDouble("h", defaultH.toDouble()).toFloat()
        val rect = RectF(x, y, x + w, y + h)
        val colorsArr = layer.optJSONArray("colors") ?: return
        if (colorsArr.length() < 2) return
        val colors = IntArray(colorsArr.length()) { idx ->
            resolveColor(colorsArr.optString(idx, ""), dom, domDark, Color.TRANSPARENT)
        }
        val stopsArr = layer.optJSONArray("stops")
        val stops = if (stopsArr != null && stopsArr.length() == colors.size) {
            FloatArray(colors.size) { idx -> stopsArr.optDouble(idx, 0.0).toFloat().coerceIn(0f, 1f) }
        } else null
        val shader = when (layer.optString("direction", "bottom").lowercase()) {
            "top" -> LinearGradient(rect.left, rect.bottom, rect.left, rect.top, colors, stops, Shader.TileMode.CLAMP)
            "left" -> LinearGradient(rect.right, rect.top, rect.left, rect.top, colors, stops, Shader.TileMode.CLAMP)
            "right" -> LinearGradient(rect.left, rect.top, rect.right, rect.top, colors, stops, Shader.TileMode.CLAMP)
            "radial" -> {
                val radius = layer.optDouble("radius_px", maxOf(w, h) * 0.72).toFloat().coerceAtLeast(1f)
                RadialGradient(rect.centerX(), rect.centerY(), radius, colors, stops, Shader.TileMode.CLAMP)
            }
            else -> LinearGradient(rect.left, rect.top, rect.left, rect.bottom, colors, stops, Shader.TileMode.CLAMP)
        }
        val corner = layer.optDouble("radius", 0.0).toFloat().coerceAtLeast(0f)
        canvas.drawRoundRect(rect, corner, corner, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
    }

    private fun drawTextLayer(canvas: Canvas, layer: JSONObject, dom: Int, domDark: Int) {
        val text = layer.optString("text", "").take(300)
        if (text.isEmpty()) return
        val x = layer.optDouble("x", 0.0).toFloat()
        val y = layer.optDouble("y", 0.0).toFloat()
        val maxW = layer.optDouble("max_w", 448.0).toFloat().coerceAtLeast(20f)
        val size = layer.optDouble("size", 24.0).toFloat().coerceIn(8f, 160f)
        val bold = layer.optBoolean("bold", false)
        val maxLines = layer.optInt("max_lines", 1).coerceIn(1, 6)
        val alignName = layer.optString("align", "left").lowercase()
        val anchor = layer.optString("anchor", "top").lowercase()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = resolveColor(layer.optString("color", "#FFFFFF"), dom, domDark, Color.WHITE)
            textSize = size
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val alignment = when (alignName) {
            "center" -> Layout.Alignment.ALIGN_CENTER
            "right" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, maxW.toInt())
            .setAlignment(alignment)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .setLineSpacing(0f, layer.optDouble("line_mult", 1.08).toFloat())
            .build()
        val drawY = if (anchor == "bottom") y - layout.height else y
        canvas.save()
        canvas.translate(x, drawY)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawPillLayer(canvas: Canvas, layer: JSONObject, dom: Int, domDark: Int) {
        val text = layer.optString("text", "").take(32)
        if (text.isEmpty()) return
        val size = layer.optDouble("size", 18.0).toFloat().coerceIn(8f, 64f)
        val hPad = layer.optDouble("h_pad", 14.0).toFloat().coerceAtLeast(4f)
        val vPad = layer.optDouble("v_pad", 6.0).toFloat().coerceAtLeast(2f)
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = resolveColor(layer.optString("color", "#FFFFFF"), dom, domDark, Color.WHITE)
            textSize = size
            typeface = Typeface.create(Typeface.DEFAULT, if (layer.optBoolean("bold", true)) Typeface.BOLD else Typeface.NORMAL)
        }
        val fm = textPaint.fontMetrics
        val pillW = textPaint.measureText(text) + hPad * 2f
        val pillH = (fm.descent - fm.ascent) + vPad * 2f
        val right = layer.optDouble("right", Double.NaN)
        val x = if (!right.isNaN()) right.toFloat() - pillW else layer.optDouble("x", 0.0).toFloat()
        val y = layer.optDouble("y", 0.0).toFloat()
        val rect = RectF(x, y, x + pillW, y + pillH)
        canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = resolveColor(layer.optString("bg", "#40FFFFFF"), dom, domDark, 0x40FFFFFF)
        })
        canvas.drawText(text, rect.left + hPad, rect.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
    }

    private fun drawProgressLayer(canvas: Canvas, layer: JSONObject, dom: Int, domDark: Int) {
        val rect = readRect(layer)
        val total = layer.optDouble("total", 0.0)
        val value = layer.optDouble("value", 0.0)
        if (total <= 0.0 || rect.width() <= 0f || rect.height() <= 0f) return
        val r = rect.height() / 2f
        canvas.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = resolveColor(layer.optString("bg", "#44FFFFFF"), dom, domDark, 0x44FFFFFF)
        })
        val frac = (value / total).coerceIn(0.0, 1.0).toFloat()
        if (frac > 0f) {
            val fillW = (rect.width() * frac).coerceAtLeast(rect.height())
            canvas.drawRoundRect(RectF(rect.left, rect.top, rect.left + fillW, rect.bottom), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = resolveColor(layer.optString("fg", "#FFFFFF"), dom, domDark, Color.WHITE)
            })
        }
    }

    private fun readRect(layer: JSONObject): RectF {
        val x = layer.optDouble("x", 0.0).toFloat()
        val y = layer.optDouble("y", 0.0).toFloat()
        val w = layer.optDouble("w", 0.0).toFloat().coerceAtLeast(0f)
        val h = layer.optDouble("h", 0.0).toFloat().coerceAtLeast(0f)
        return RectF(x, y, x + w, y + h)
    }

    private fun sampleDominantColor(bmp: Bitmap): Int {
        val tiny = Bitmap.createScaledBitmap(bmp, 16, 16, true)
        return try {
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var n = 0L
            for (y in 0 until tiny.height) {
                for (x in 0 until tiny.width) {
                    val px = tiny.getPixel(x, y)
                    if (Color.alpha(px) < 128) continue
                    rSum += Color.red(px)
                    gSum += Color.green(px)
                    bSum += Color.blue(px)
                    n++
                }
            }
            if (n == 0L) 0xFF283244.toInt() else Color.rgb((rSum / n).toInt(), (gSum / n).toInt(), (bSum / n).toInt())
        } finally {
            tiny.recycle()
        }
    }

    private fun darkenColor(color: Int, valueFactor: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * 1.15f).coerceIn(0f, 1f)
        hsv[2] = (hsv[2] * valueFactor).coerceIn(0.06f, 0.28f)
        return Color.HSVToColor(hsv)
    }

    private fun resolveColor(raw: String, dom: Int, domDark: Int, fallback: Int): Int {
        val s = raw.trim()
        if (s.isEmpty()) return fallback
        if (s.equals("dominant", ignoreCase = true)) return dom
        if (s.equals("dominant_dark", ignoreCase = true)) return domDark
        if (s.startsWith("dominant_dark:", ignoreCase = true) || s.startsWith("dominant:", ignoreCase = true)) {
            val base = if (s.startsWith("dominant_dark:", ignoreCase = true)) domDark else dom
            val alphaHex = s.substringAfter(':')
            val alpha = alphaHex.toIntOrNull(16)?.coerceIn(0, 255) ?: 255
            return Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base))
        }
        return try {
            Color.parseColor(s)
        } catch (_: Exception) {
            fallback
        }
    }
}
