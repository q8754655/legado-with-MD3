package io.legado.app.feature.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import io.legado.app.feature.reader.core.model.ReaderChapterHeader

/**
 * 章首封面主题绘制：
 * - 全书首页：始终整屏封面（contain + 主色铺底），所有主题保持一致；
 * - 其余章首：按主题绘制在同一块预留区域（内容区宽 × coverHeightPx）内：
 *   1 卷首画报 / 2 书脊页眉 / 3 封面暗纹 / 4 卷首分隔页 / 其余为掌阅右上角小卡。
 */
internal fun drawThemedChapterHeader(
    canvas: Canvas,
    header: ReaderChapterHeader,
    bitmap: Bitmap?,
) {
    val save = canvas.save()
    try {
        val dst = RectF(
            header.leftPx,
            header.topPx,
            header.leftPx + header.widthPx,
            header.topPx + header.heightPx,
        )
        if (dst.width() <= 1f || dst.height() <= 1f) return
        if (header.fullScreen) {
            drawFullScreenCover(canvas, header, dst, bitmap)
            return
        }
        when (header.style) {
            1 -> drawPosterHeader(canvas, header, dst, bitmap)
            2 -> drawSpineHeader(canvas, header, dst, bitmap)
            3 -> drawPatternHeader(canvas, header, dst, bitmap)
            4 -> drawDividerHeader(canvas, header, dst, bitmap)
            else -> drawSmallCoverCard(canvas, header, dst, bitmap)
        }
    } finally {
        canvas.restoreToCount(save)
    }
}

private fun fillPaint(color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color
    style = Paint.Style.FILL
}

private fun bmpPaint(alpha: Int = 255): Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
    this.alpha = alpha.coerceIn(0, 255)
}

private fun withAlpha(color: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
    return (color and 0x00FFFFFF) or (a shl 24)
}

private fun lighten(color: Int, fraction: Float): Int {
    val f = fraction.coerceIn(0f, 1f)
    val r = ((color shr 16) and 0xFF)
    val g = ((color shr 8) and 0xFF)
    val b = (color and 0xFF)
    val nr = (r + (255 - r) * f).toInt()
    val ng = (g + (255 - g) * f).toInt()
    val nb = (b + (255 - b) * f).toInt()
    return (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
}

private fun clipRound(canvas: Canvas, rect: RectF, radius: Float) {
    val r = radius.coerceAtLeast(0f)
    if (r <= 0.5f) {
        canvas.clipRect(rect)
        return
    }
    val path = Path().apply {
        addRoundRect(rect, r, r, Path.Direction.CW)
    }
    canvas.clipPath(path)
}

/** centerCrop 绘制（与章首小卡原有取景一致）。 */
private fun drawCoverCrop(
    canvas: Canvas,
    bitmap: Bitmap?,
    dst: RectF,
    paint: Paint,
) {
    if (bitmap == null || bitmap.isRecycled) return
    val bw = bitmap.width.toFloat()
    val bh = bitmap.height.toFloat()
    if (bw <= 0f || bh <= 0f || dst.width() <= 1f || dst.height() <= 1f) return
    val scale = maxOf(dst.width() / bw, dst.height() / bh)
    val dw = bw * scale
    val dh = bh * scale
    val sl = ((dw - dst.width()) / 2f / scale).toInt().coerceIn(0, bitmap.width - 1)
    val st = ((dh - dst.height()) / 2f / scale).toInt().coerceIn(0, bitmap.height - 1)
    val sr = (sl + dst.width() / scale).toInt().coerceIn(sl + 1, bitmap.width)
    val sb = (st + dst.height() / scale).toInt().coerceIn(st + 1, bitmap.height)
    canvas.drawBitmap(bitmap, Rect(sl, st, sr, sb), dst, paint)
}

private fun fitText(text: String, paint: TextPaint, maxWidth: Float): String {
    if (text.isEmpty() || maxWidth <= 1f) return ""
    if (paint.measureText(text) <= maxWidth) return text
    return TextUtils.ellipsize(text, paint, maxWidth, TextUtils.TruncateAt.END)?.toString() ?: text
}

private fun chapterLabel(header: ReaderChapterHeader): String = "第 ${header.chapterIndex + 1} 章"

/** 全书首页整屏封面：contain 居中 + 主色铺底，绝不放大裁切。 */
private fun drawFullScreenCover(
    canvas: Canvas,
    header: ReaderChapterHeader,
    dst: RectF,
    bitmap: Bitmap?,
) {
    val bg = if (header.fullScreenBackdropColorArgb != 0) {
        header.fullScreenBackdropColorArgb
    } else {
        0xFF1A1A1A.toInt()
    }
    canvas.drawRect(dst, fillPaint(bg))
    if (bitmap != null && !bitmap.isRecycled) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw > 0f && bh > 0f) {
            val scale = minOf(dst.width() / bw, dst.height() / bh)
            val dw = bw * scale
            val dh = bh * scale
            val dx = dst.left + (dst.width() - dw) / 2f
            val dy = dst.top + (dst.height() - dh) / 2f
            canvas.drawBitmap(bitmap, null, RectF(dx, dy, dx + dw, dy + dh), paint)
        }
    }
}

/** 0 掌阅封面：右上角圆角小封面卡。 */
private fun drawSmallCoverCard(
    canvas: Canvas,
    header: ReaderChapterHeader,
    dst: RectF,
    bitmap: Bitmap?,
) {
    val radius = dst.width() * header.coverRadiusRatio.coerceIn(0.025f, 0.14f)
    val save = canvas.save()
    try {
        clipRound(canvas, dst, radius)
        canvas.drawRect(dst, fillPaint(0xFFBDBDBD.toInt()))
        drawCoverCrop(canvas, bitmap, dst, bmpPaint())
    } finally {
        canvas.restoreToCount(save)
    }
}

/** 1 卷首画报：整幅封面画报 + 渐变压暗 + 主色竖条 + 章节号/标题。 */
private fun drawPosterHeader(
    canvas: Canvas,
    header: ReaderChapterHeader,
    dst: RectF,
    bitmap: Bitmap?,
) {
    val radius = header.widthPx * header.coverRadiusRatio.coerceIn(0f, 0.2f)
    val save = canvas.save()
    try {
        clipRound(canvas, dst, radius)
        canvas.drawRect(dst, fillPaint(0xFF2B2B2B.toInt()))
        drawCoverCrop(canvas, bitmap, dst, bmpPaint())
        val h = dst.height()
        val w = dst.width()
        val grad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                dst.left, dst.top, dst.right, dst.bottom,
                intArrayOf(0xF0121212.toInt(), 0x8C121212.toInt(), 0x24121212),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(dst, grad)
        val pad = h * 0.12f
        val barW = (h * 0.045f).coerceAtLeast(3f)
        val accent = header.accentArgb
        if (header.showTitle) {
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFFFFFF.toInt()
                typeface = Typeface.DEFAULT_BOLD
                textSize = (minOf(h * 0.19f, w * 0.085f) * header.titleScale).coerceAtLeast(9f)
            }
            val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = lighten(accent, 0.35f)
                typeface = Typeface.DEFAULT_BOLD
                textSize = (titlePaint.textSize * 0.52f).coerceAtLeast(8f)
            }
            val hasTitle = header.chapterTitle.isNotBlank()
            val label = chapterLabel(header)
            val titleBaseline = dst.bottom - pad
            val labelBaseline = if (hasTitle) {
                titleBaseline - titlePaint.textSize * 1.15f
            } else {
                titleBaseline
            }
            val textX = dst.left + pad + barW + h * 0.055f
            // 主色竖条贯穿章节号与标题
            val barTop = if (hasTitle) labelBaseline - labelPaint.textSize * 0.95f else labelBaseline - labelPaint.textSize * 0.95f
            canvas.drawRect(textX - barW - h * 0.045f, barTop, textX - h * 0.045f, titleBaseline + 2f, fillPaint(accent))
            canvas.drawText(label, textX, labelBaseline, labelPaint)
            if (hasTitle) {
                val title = fitText(header.chapterTitle, titlePaint, dst.right - pad - textX)
                if (title.isNotEmpty()) canvas.drawText(title, textX, titleBaseline, titlePaint)
            }
        } else {
            canvas.drawRect(dst.left + pad, dst.bottom - pad * 1.4f, dst.left + pad + barW, dst.bottom - pad * 0.6f, fillPaint(accent))
        }
    } finally {
        canvas.restoreToCount(save)
    }
}

/** 2 书脊页眉：左侧书脊封面条 + 主色竖线 + 章节号/标题 + 细分隔线。 */
private fun drawSpineHeader(
    canvas: Canvas,
    header: ReaderChapterHeader,
    dst: RectF,
    bitmap: Bitmap?,
) {
    val h = dst.height()
    val w = dst.width()
    val textColor = if (header.titleColorArgb != 0) header.titleColorArgb else 0xFF333333.toInt()
    val accent = header.accentArgb
    val save = canvas.save()
    try {
        clipRound(canvas, dst, w * header.coverRadiusRatio.coerceIn(0.02f, 0.12f))
        canvas.drawRect(dst, fillPaint(withAlpha(textColor, 0.07f)))
        val spineW = h * 0.62f
        val coverDst = RectF(dst.left, dst.top, dst.left + spineW, dst.bottom)
        val coverSave = canvas.save()
        clipRound(canvas, coverDst, h * 0.06f)
        canvas.drawRect(coverDst, fillPaint(withAlpha(accent, 0.28f)))
        drawCoverCrop(canvas, bitmap, coverDst, bmpPaint())
        canvas.restoreToCount(coverSave)

        val accentX = dst.left + spineW + h * 0.12f
        val barW = (h * 0.04f).coerceAtLeast(3f)
        canvas.drawRect(accentX, dst.top + h * 0.2f, accentX + barW, dst.bottom - h * 0.2f, fillPaint(accent))
        val textX = accentX + barW + h * 0.1f
        val pad = h * 0.07f
        if (header.showTitle) {
            val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accent
                typeface = Typeface.DEFAULT_BOLD
                textSize = (h * 0.095f).coerceAtLeast(8f)
            }
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = textColor
                typeface = Typeface.DEFAULT_BOLD
                textSize = (h * 0.17f * header.titleScale).coerceAtLeast(10f)
            }
            val hasTitle = header.chapterTitle.isNotBlank()
            val labelBaseline = if (hasTitle) dst.top + h * 0.38f else dst.top + h * 0.58f
            val titleBaseline = dst.top + h * 0.64f
            val label = chapterLabel(header)
            val maxW = dst.right - pad - textX
            canvas.drawText(fitText(label, labelPaint, maxW), textX, labelBaseline, labelPaint)
            if (hasTitle) {
                val title = fitText(header.chapterTitle, titlePaint, maxW)
                if (title.isNotEmpty()) canvas.drawText(title, textX, titleBaseline, titlePaint)
            }
            // 细分隔线
            val lineY = titleBaseline + h * 0.09f
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    textX, lineY, dst.right - pad, lineY,
                    intArrayOf(withAlpha(textColor, 0.35f), withAlpha(textColor, 0f)),
                    null, Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(textX, lineY, dst.right - pad, lineY + (h * 0.012f).coerceAtLeast(1f), linePaint)
        } else {
            canvas.drawRect(accentX, dst.top + h * 0.35f, accentX + barW, dst.bottom - h * 0.35f, fillPaint(accent))
        }
    } finally {
        canvas.restoreToCount(save)
    }
}

/** 3 封面暗纹：封面以低透明度铺作暗纹，主色竖条 + 标题浮于其上。 */
private fun drawPatternHeader(
    canvas: Canvas,
    header: ReaderChapterHeader,
    dst: RectF,
    bitmap: Bitmap?,
) {
    val h = dst.height()
    val w = dst.width()
    val textColor = if (header.titleColorArgb != 0) header.titleColorArgb else 0xFF333333.toInt()
    val accent = header.accentArgb
    val alpha = header.coverAlpha.coerceIn(0.03f, 0.6f)
    val save = canvas.save()
    try {
        clipRound(canvas, dst, w * header.coverRadiusRatio.coerceIn(0.02f, 0.16f))
        canvas.drawRect(dst, fillPaint(withAlpha(accent, 0.06f)))
        drawCoverCrop(canvas, bitmap, dst, bmpPaint((alpha * 255f).toInt()))
        // 左侧轻渐变，避免暗纹与标题打架
        val grad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                dst.left, dst.top, dst.left + w * 0.62f, dst.top,
                intArrayOf(withAlpha(accent, alpha * 0.5f), withAlpha(accent, 0f)),
                null, Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(dst, grad)
        val pad = h * 0.12f
        val barW = (h * 0.045f).coerceAtLeast(3f)
        if (header.showTitle) {
            val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accent
                typeface = Typeface.DEFAULT_BOLD
                textSize = (h * 0.085f).coerceAtLeast(8f)
            }
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = textColor
                typeface = Typeface.DEFAULT_BOLD
                textSize = (h * 0.19f * header.titleScale).coerceAtLeast(10f)
            }
            val hasTitle = header.chapterTitle.isNotBlank()
            val labelBaseline = if (hasTitle) dst.top + h * 0.40f else dst.top + h * 0.58f
            val titleBaseline = dst.top + h * 0.66f
            val textX = dst.left + pad + barW + h * 0.055f
            canvas.drawRect(dst.left + pad, labelBaseline - labelPaint.textSize * 0.95f, dst.left + pad + barW, titleBaseline + 2f, fillPaint(accent))
            val maxW = dst.right - pad - textX
            canvas.drawText(fitText(chapterLabel(header), labelPaint, maxW), textX, labelBaseline, labelPaint)
            if (hasTitle) {
                val title = fitText(header.chapterTitle, titlePaint, maxW)
                if (title.isNotEmpty()) canvas.drawText(title, textX, titleBaseline, titlePaint)
            }
        } else {
            canvas.drawRect(dst.left + pad, dst.bottom - pad * 1.4f, dst.left + pad + barW, dst.bottom - pad * 0.6f, fillPaint(accent))
        }
    } finally {
        canvas.restoreToCount(save)
    }
}

/** 4 卷首分隔页：左侧小方封面 + 章节号/标题 + 主色渐隐分隔线（无底色块，留白克制）。 */
private fun drawDividerHeader(
    canvas: Canvas,
    header: ReaderChapterHeader,
    dst: RectF,
    bitmap: Bitmap?,
) {
    val h = dst.height()
    val w = dst.width()
    val textColor = if (header.titleColorArgb != 0) header.titleColorArgb else 0xFF333333.toInt()
    val accent = header.accentArgb
    val coverSize = h * 0.72f
    val coverTop = dst.top + (h - coverSize) / 2f
    val coverDst = RectF(dst.left, coverTop, dst.left + coverSize, coverTop + coverSize)
    val coverSave = canvas.save()
    try {
        clipRound(canvas, coverDst, coverSize * 0.12f)
        canvas.drawRect(coverDst, fillPaint(withAlpha(accent, 0.24f)))
        drawCoverCrop(canvas, bitmap, coverDst, bmpPaint())
    } finally {
        canvas.restoreToCount(coverSave)
    }
    val textX = dst.left + coverSize + h * 0.14f
    val pad = h * 0.08f
    val maxW = (dst.right - pad - textX).coerceAtLeast(1f)
    if (header.showTitle) {
        val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            typeface = Typeface.DEFAULT_BOLD
            textSize = (h * 0.085f).coerceAtLeast(8f)
        }
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            typeface = Typeface.DEFAULT_BOLD
            textSize = (minOf(h * 0.18f, w * 0.07f) * header.titleScale).coerceAtLeast(10f)
        }
        val hasTitle = header.chapterTitle.isNotBlank()
        val labelBaseline = if (hasTitle) dst.top + h * 0.38f else dst.top + h * 0.55f
        val titleBaseline = dst.top + h * 0.64f
        canvas.drawText(fitText(chapterLabel(header), labelPaint, maxW), textX, labelBaseline, labelPaint)
        if (hasTitle) {
            val title = fitText(header.chapterTitle, titlePaint, maxW)
            if (title.isNotEmpty()) canvas.drawText(title, textX, titleBaseline, titlePaint)
        }
        // 分隔线：主色向右渐隐
        val lineY = dst.top + h * 0.80f
        val lineH = (h * 0.014f).coerceAtLeast(1f)
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                textX, lineY, textX + maxW, lineY,
                intArrayOf(accent, withAlpha(accent, 0f)),
                null, Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(textX, lineY, textX + maxW, lineY + lineH, linePaint)
    } else {
        val lineY = dst.top + h * 0.50f
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                textX, lineY, textX + maxW, lineY,
                intArrayOf(accent, withAlpha(accent, 0f)),
                null, Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(textX, lineY, textX + maxW, lineY + (h * 0.014f).coerceAtLeast(1f), linePaint)
    }
}
