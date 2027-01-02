package com.anonymousx97.rei.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import com.anonymousx97.rei.ReiApp
import com.anonymousx97.rei.mem.MemStore
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Generic JSON-driven RAM card renderer skeleton (`Canvas`/`Bitmap` only, zero dependencies,
 * `minSdk = 24`). Contains zero domain/music-specific strings — Python supplies all labels,
 * timestamps, progress values, and optional `MemStore` art/icon handles.
 */
internal object CardRenderer {
    private const val CARD_W = 1080
    private const val CARD_H = 380
    private const val CARD_RADIUS = 44f
    private const val PAD = 42f
    private const val ART_SIZE = 248f
    private const val ART_RADIUS = 28f
    private const val ICON_SIZE = 34f
    private const val MAX_TITLE_CHARS = 160
    private const val MAX_SUB_CHARS = 160
    private const val MAX_META_CHARS = 120
    private const val MAX_BADGE_CHARS = 32
    private const val MAX_TIME_CHARS = 16

    fun renderToMem(
        app: ReiApp,
        moduleId: String?,
        specJson: String
    ): Pair<JSONObject?, String?> {
        val spec = try {
            JSONObject(specJson)
        } catch (_: Exception) {
            return null to "invalid_args"
        }
        if (spec.has("layers")) {
            return CardLayerRenderer.render(app, moduleId, spec)
        }
        val title = spec.optString("title", "").trim().take(MAX_TITLE_CHARS)
        if (title.isEmpty()) return null to "invalid_args"
        val subtitle = spec.optString("subtitle", "").trim().take(MAX_SUB_CHARS)
        val meta = spec.optString("meta", "").trim().take(MAX_META_CHARS)
        val badge = spec.optString("badge", "").trim().take(MAX_BADGE_CHARS)
        val timeLeft = spec.optString("time_left", "").trim().take(MAX_TIME_CHARS)
        val timeRight = spec.optString("time_right", "").trim().take(MAX_TIME_CHARS)
        val progress = if (spec.has("progress") && !spec.isNull("progress")) spec.optDouble("progress", -1.0) else -1.0
        val total = if (spec.has("total") && !spec.isNull("total")) spec.optDouble("total", -1.0) else -1.0
        val quality = spec.optInt("quality", 85).coerceIn(30, 95)
        val maxBytes = spec.optInt("max_bytes", 0).coerceAtLeast(0)
        val outputFormat = resolveOutputFormat(spec.optString("format", "jpeg"))
        val displayName = spec.optString("display_name", outputFormat.defaultName).ifBlank { outputFormat.defaultName }.take(64)
        val mimeType = spec.optString("mime_type", outputFormat.defaultMime).trim().ifBlank { outputFormat.defaultMime }.take(128)
        val fitSquare = spec.optInt("fit_square", 0).let { if (it in 64..1024) it else 0 }

        val artBmp = decodeMemBitmap(app, spec.optString("art_mem_id", ""))
        val iconBmp = decodeMemBitmap(app, spec.optString("icon_mem_id", ""))
        val fallbackGlyph = spec.optString("fallback_glyph", "").take(2)
        var cardBmp: Bitmap? = null
        var tinyBg: Bitmap? = null
        val isSquare = fitSquare > 0
        val outW = if (isSquare) fitSquare else CARD_W
        val outH = if (isSquare) fitSquare else CARD_H
        return try {
            cardBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(cardBmp)
            val cardRect = RectF(0f, 0f, outW.toFloat(), outH.toFloat())
            val radius = if (isSquare) outW * 0.11f else CARD_RADIUS
            val clipPath = Path().apply { addRoundRect(cardRect, radius, radius, Path.Direction.CW) }
            canvas.save()
            canvas.clipPath(clipPath)

            // Backdrop: downscaled bilinear album art (blur-style) or smooth dark gradient.
            if (artBmp != null) {
                tinyBg = Bitmap.createScaledBitmap(artBmp, 16, 16, true)
                val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                canvas.drawBitmap(tinyBg, Rect(0, 0, tinyBg.width, tinyBg.height), cardRect, bgPaint)
                canvas.drawRect(cardRect, Paint().apply { color = 0xB80E1117.toInt() })
                canvas.drawRect(
                    cardRect,
                    Paint().apply {
                        shader = LinearGradient(
                            0f, 0f, outW.toFloat(), outH.toFloat(),
                            0x33000000, 0xCC0A0C10.toInt(), Shader.TileMode.CLAMP
                        )
                    }
                )
            } else {
                canvas.drawRect(
                    cardRect,
                    Paint().apply {
                        shader = LinearGradient(
                            0f, 0f, outW.toFloat(), outH.toFloat(),
                            0xFF1F2633.toInt(), 0xFF12151C.toInt(), Shader.TileMode.CLAMP
                        )
                    }
                )
            }

            if (isSquare) {
                drawSquareContent(
                    canvas = canvas,
                    size = outW.toFloat(),
                    title = title,
                    subtitle = subtitle,
                    meta = meta,
                    badge = badge,
                    timeLeft = timeLeft,
                    timeRight = timeRight,
                    progress = progress,
                    total = total,
                    artBmp = artBmp,
                    iconBmp = iconBmp,
                    fallbackGlyph = fallbackGlyph
                )
            } else {
                drawWideContent(
                    canvas = canvas,
                    title = title,
                    subtitle = subtitle,
                    meta = meta,
                    badge = badge,
                    timeLeft = timeLeft,
                    timeRight = timeRight,
                    progress = progress,
                    total = total,
                    artBmp = artBmp,
                    iconBmp = iconBmp,
                    fallbackGlyph = fallbackGlyph
                )
            }

            // Subtle outer hairline border.
            canvas.restore()
            canvas.drawRoundRect(
                RectF(1f, 1f, outW - 1f, outH - 1f),
                radius, radius,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2f
                    color = 0x26FFFFFF
                }
            )

            return compressAndStore(
                app = app,
                moduleId = moduleId,
                bitmap = cardBmp,
                outputFormat = outputFormat,
                quality = quality,
                mimeType = mimeType,
                displayName = displayName,
                maxBytes = maxBytes
            )
        } catch (_: Exception) {
            null to "action_failed"
        } finally {
            tinyBg?.recycle()
            cardBmp?.recycle()
            artBmp?.recycle()
            iconBmp?.recycle()
        }
    }

    internal data class OutputFormat(
        val compressFormat: Bitmap.CompressFormat,
        val isLossless: Boolean,
        val defaultName: String,
        val defaultMime: String
    )

    internal fun resolveOutputFormat(raw: String): OutputFormat = when (raw.trim().lowercase()) {
        "webp" -> {
            @Suppress("DEPRECATION")
            val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
            OutputFormat(fmt, isLossless = false, defaultName = "card.webp", defaultMime = "image/webp")
        }
        "png" -> OutputFormat(Bitmap.CompressFormat.PNG, isLossless = true, defaultName = "card.png", defaultMime = "image/png")
        else -> OutputFormat(Bitmap.CompressFormat.JPEG, isLossless = false, defaultName = "card.jpg", defaultMime = "image/jpeg")
    }

    internal fun compressAndStore(
        app: ReiApp,
        moduleId: String?,
        bitmap: Bitmap,
        outputFormat: OutputFormat,
        quality: Int,
        mimeType: String,
        displayName: String,
        maxBytes: Int = 0
    ): Pair<JSONObject?, String?> {
        var q = quality.coerceIn(30, 95)
        var bytes: ByteArray? = null
        while (true) {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(outputFormat.compressFormat, q, out)) {
                return null to "compress_failed"
            }
            bytes = out.toByteArray()
            if (outputFormat.isLossless || maxBytes <= 0 || bytes.size <= maxBytes || q <= 30) break
            q = (q - 10).coerceAtLeast(30)
        }
        val finalBytes = bytes ?: return null to "compress_failed"
        val extModule = moduleId?.let { app.sessionManager.modulePayloadBytes(it) } ?: 0L
        val memId = app.memStore.put(
            bytes = finalBytes,
            mimeType = mimeType,
            displayName = displayName,
            moduleId = moduleId,
            ttlMs = MemStore.DEFAULT_TTL_MS,
            maxGlobalBytes = app.ramPolicy.getMaxRamBytes(),
            currentExternalGlobalBytes = app.currentNonMemRamBytes(),
            currentExternalModuleBytes = extModule
        ) ?: return null to "quota_exceeded"
        return JSONObject()
            .put("mem_id", memId)
            .put("width", bitmap.width)
            .put("height", bitmap.height)
            .put("size", finalBytes.size) to null
    }

    private fun drawWideContent(
        canvas: Canvas,
        title: String,
        subtitle: String,
        meta: String,
        badge: String,
        timeLeft: String,
        timeRight: String,
        progress: Double,
        total: Double,
        artBmp: Bitmap?,
        iconBmp: Bitmap?,
        fallbackGlyph: String
    ) {
        val artTop = (CARD_H - ART_SIZE) / 2f
        val artRect = RectF(PAD, artTop, PAD + ART_SIZE, artTop + ART_SIZE)
        drawRoundedArt(canvas, artBmp, artRect, ART_RADIUS, fallbackGlyph, 96f)

        val textX = artRect.right + 38f
        val rightEdge = CARD_W - PAD
        val textWidth = (rightEdge - textX).coerceAtLeast(100f)

        var metaX = textX
        val topY = artTop + 8f
        if (iconBmp != null) {
            val iconRect = RectF(metaX, topY, metaX + ICON_SIZE, topY + ICON_SIZE)
            canvas.drawBitmap(iconBmp, null, iconRect, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            metaX += ICON_SIZE + 14f
        }
        val badgeWidth = drawBadge(canvas, badge, rightEdge, topY - 4f, topY + ICON_SIZE + 4f, 24f, 17f)
        if (meta.isNotEmpty()) {
            val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xCCFFFFFF.toInt()
                textSize = 26f
            }
            val avail = (rightEdge - metaX - (if (badgeWidth > 0f) badgeWidth + 16f else 0f)).coerceAtLeast(60f)
            val ell = TextUtils.ellipsize(meta, metaPaint, avail, TextUtils.TruncateAt.END).toString()
            val fm = metaPaint.fontMetrics
            canvas.drawText(ell, metaX, topY + ICON_SIZE / 2f - (fm.ascent + fm.descent) / 2f, metaPaint)
        }

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 46f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(TextUtils.ellipsize(title, titlePaint, textWidth, TextUtils.TruncateAt.END).toString(), textX, artTop + 114f, titlePaint)

        if (subtitle.isNotEmpty()) {
            val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xD0FFFFFF.toInt()
                textSize = 32f
            }
            canvas.drawText(TextUtils.ellipsize(subtitle, subPaint, textWidth, TextUtils.TruncateAt.END).toString(), textX, artTop + 164f, subPaint)
        }

        drawProgressRow(canvas, textX, rightEdge, artTop + ART_SIZE - 42f, 10f, artTop + ART_SIZE - 4f, progress, total, timeLeft, timeRight, 23f)
    }

    private fun drawSquareContent(
        canvas: Canvas,
        size: Float,
        title: String,
        subtitle: String,
        meta: String,
        badge: String,
        timeLeft: String,
        timeRight: String,
        progress: Double,
        total: Double,
        artBmp: Bitmap?,
        iconBmp: Bitmap?,
        fallbackGlyph: String
    ) {
        val s = size / 512f
        val pad = 32f * s
        val rightEdge = size - pad
        val textWidth = (rightEdge - pad).coerceAtLeast(80f)

        // Top row: optional icon + meta on left, optional badge pill on right.
        val topY = 26f * s
        val iconSz = 28f * s
        var metaX = pad
        if (iconBmp != null) {
            canvas.drawBitmap(iconBmp, null, RectF(metaX, topY, metaX + iconSz, topY + iconSz), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            metaX += iconSz + 10f * s
        }
        val badgeWidth = drawBadge(canvas, badge, rightEdge, topY - 4f * s, topY + iconSz + 4f * s, 18f * s, 13f * s)
        if (meta.isNotEmpty()) {
            val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xCCFFFFFF.toInt()
                textSize = 20f * s
            }
            val avail = (rightEdge - metaX - (if (badgeWidth > 0f) badgeWidth + 10f * s else 0f)).coerceAtLeast(50f)
            val ell = TextUtils.ellipsize(meta, metaPaint, avail, TextUtils.TruncateAt.END).toString()
            val fm = metaPaint.fontMetrics
            canvas.drawText(ell, metaX, topY + iconSz / 2f - (fm.ascent + fm.descent) / 2f, metaPaint)
        }

        // Large centered square album art.
        val hasProgress = (total > 0.0 && progress >= 0.0) || timeLeft.isNotEmpty() || timeRight.isNotEmpty()
        val artSz = (if (hasProgress) 236f else 270f) * s
        val artLeft = (size - artSz) / 2f
        val artTop = 74f * s
        drawRoundedArt(canvas, artBmp, RectF(artLeft, artTop, artLeft + artSz, artTop + artSz), 26f * s, fallbackGlyph, 92f * s)

        // Centered bold title & subtitle.
        val titleY = artTop + artSz + 46f * s
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f * s
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val titleEll = TextUtils.ellipsize(title, titlePaint, textWidth, TextUtils.TruncateAt.END).toString()
        canvas.drawText(titleEll, size / 2f, titleY, titlePaint)

        if (subtitle.isNotEmpty()) {
            val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xD0FFFFFF.toInt()
                textSize = 24f * s
                textAlign = Paint.Align.CENTER
            }
            val subEll = TextUtils.ellipsize(subtitle, subPaint, textWidth, TextUtils.TruncateAt.END).toString()
            canvas.drawText(subEll, size / 2f, titleY + 34f * s, subPaint)
        }

        if (hasProgress) {
            drawProgressRow(canvas, pad, rightEdge, size - 68f * s, 9f * s, size - 30f * s, progress, total, timeLeft, timeRight, 19f * s)
        }
    }

    private fun drawRoundedArt(
        canvas: Canvas,
        artBmp: Bitmap?,
        artRect: RectF,
        radius: Float,
        fallbackGlyph: String,
        glyphSize: Float
    ) {
        val artPath = Path().apply { addRoundRect(artRect, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(artPath)
        if (artBmp != null) {
            drawCenterCrop(canvas, artBmp, artRect)
        } else {
            canvas.drawRect(artRect, Paint().apply { color = 0x28FFFFFF })
            if (fallbackGlyph.isNotEmpty()) {
                val fallbackPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0x88FFFFFF.toInt()
                    textSize = glyphSize
                    textAlign = Paint.Align.CENTER
                }
                val fm = fallbackPaint.fontMetrics
                canvas.drawText(fallbackGlyph, artRect.centerX(), artRect.centerY() - (fm.ascent + fm.descent) / 2f, fallbackPaint)
            }
        }
        canvas.restore()
    }

    private fun drawBadge(
        canvas: Canvas,
        badge: String,
        rightEdge: Float,
        top: Float,
        bottom: Float,
        textSize: Float,
        hPad: Float
    ): Float {
        if (badge.isEmpty()) return 0f
        val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val badgeWidth = badgePaint.measureText(badge) + hPad * 2f
        val badgeRect = RectF(rightEdge - badgeWidth, top, rightEdge, bottom)
        val r = (bottom - top) / 2f
        canvas.drawRoundRect(badgeRect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF })
        val fm = badgePaint.fontMetrics
        canvas.drawText(badge, badgeRect.left + hPad, badgeRect.centerY() - (fm.ascent + fm.descent) / 2f, badgePaint)
        return badgeWidth
    }

    private fun drawProgressRow(
        canvas: Canvas,
        leftEdge: Float,
        rightEdge: Float,
        barY: Float,
        barH: Float,
        timeY: Float,
        progress: Double,
        total: Double,
        timeLeft: String,
        timeRight: String,
        timeSize: Float
    ) {
        val width = (rightEdge - leftEdge).coerceAtLeast(40f)
        if (total > 0.0 && progress >= 0.0) {
            val r = barH / 2f
            canvas.drawRoundRect(RectF(leftEdge, barY, rightEdge, barY + barH), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x44FFFFFF })
            val frac = (progress / total).coerceIn(0.0, 1.0).toFloat()
            if (frac > 0f) {
                canvas.drawRoundRect(RectF(leftEdge, barY, leftEdge + (width * frac).coerceAtLeast(barH), barY + barH), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            }
        }
        if (timeLeft.isNotEmpty() || timeRight.isNotEmpty()) {
            val timePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xBBFFFFFF.toInt()
                textSize = timeSize
            }
            if (timeLeft.isNotEmpty()) canvas.drawText(timeLeft, leftEdge, timeY, timePaint)
            if (timeRight.isNotEmpty()) canvas.drawText(timeRight, rightEdge - timePaint.measureText(timeRight), timeY, timePaint)
        }
    }

    internal fun decodeMemBitmap(app: ReiApp, memId: String): Bitmap? {
        if (memId.isBlank()) return null
        val bytes = app.memStore.get(memId)?.bytes ?: return null
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    internal fun drawCenterCrop(
        canvas: Canvas,
        src: Bitmap,
        dst: RectF,
        paint: Paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    ) {
        val srcRatio = src.width.toFloat() / src.height.coerceAtLeast(1)
        val dstRatio = dst.width() / dst.height().coerceAtLeast(1f)
        val srcRect = if (srcRatio > dstRatio) {
            val cropW = (src.height * dstRatio).toInt()
            val left = (src.width - cropW) / 2
            Rect(left, 0, left + cropW, src.height)
        } else {
            val cropH = (src.width / dstRatio).toInt()
            val top = (src.height - cropH) / 2
            Rect(0, top, src.width, top + cropH)
        }
        canvas.drawBitmap(src, srcRect, dst, paint)
    }
}
