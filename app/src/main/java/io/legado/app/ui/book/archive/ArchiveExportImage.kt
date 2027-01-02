package io.legado.app.ui.book.archive

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import io.legado.app.domain.model.BookArchive
import io.legado.app.domain.model.BookCodex

/**
 * 伴读档案导出长图：把 Markdown 版档案内容排成手机长图（纯 Canvas，无 Compose 依赖）。
 * 内容复用 ArchiveExport.toMarkdown 的输出，按行给样式（#/##/###/引用/列表分级）。
 *
 * 长书内容超出单页上限时按 [PAGE_MAX_HEIGHT] 自动分页成多张（页脚标「页码 / 总页数」），
 * 避免旧版 `coerceAtMost(24000)` 静默截断丢内容。
 */
internal object ArchiveExportImage {

    private const val W = 1080
    private const val PAD = 64f
    private const val CONTENT_W = W - PAD * 2

    /** 单张长图的最大高度（像素）。手机相册/微信看图 7000px 左右最稳，超出就分页。 */
    private const val PAGE_MAX_HEIGHT = 7000
    private const val FOOTER_RESERVE = 56

    private data class Line(val text: String, val size: Float, val color: Int, val bold: Boolean = false, val gap: Int = 8)

    private fun accentOf(archive: BookArchive): Int {
        val hue = archive.theme.hue.toFloat().coerceIn(0f, 360f)
        return Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.88f))
    }

    private fun stripMd(s: String): String =
        s.replace("**", "").replace("__", "").replace("`", "")

    private fun buildLines(archive: BookArchive, bookName: String, author: String, codex: BookCodex? = null): List<Line> {
        val md = ArchiveExport.toMarkdown(archive, bookName, author, codex)
        val accent = accentOf(archive)
        val white = Color.rgb(240, 237, 246)
        val body = Color.rgb(226, 221, 236)
        val meta = Color.rgb(158, 152, 172)
        val small = Color.rgb(196, 191, 210)
        return md.lines().mapNotNull { raw ->
            val l = raw.trimEnd()
            when {
                l.startsWith("# ") -> Line(stripMd(l.removePrefix("# ")), 60f, Color.WHITE, bold = true, gap = 18)
                l.startsWith("## ") -> Line(stripMd(l.removePrefix("## ")), 48f, accent, bold = true, gap = 16)
                l.startsWith("### ") -> Line(stripMd(l.removePrefix("### ")), 42f, white, bold = true, gap = 12)
                l == ">" -> null
                l.startsWith("> ") -> Line(stripMd(l.removePrefix("> ")), 33f, meta, gap = 6)
                l.startsWith("  - ") -> Line("　　· " + stripMd(l.trim()), 33f, small, gap = 6)
                l.startsWith("- ") -> Line("· " + stripMd(l.removePrefix("- ")), 38f, body, gap = 8)
                l.isBlank() -> Line("", 18f, body, gap = 7)
                l.startsWith("_") && l.endsWith("_") && l.length > 2 ->
                    Line(stripMd(l.trim('_')), 33f, meta, gap = 6)
                else -> Line(stripMd(l), 38f, body, gap = 8)
            }
        }
    }

    /** 按像素宽断行（中文逐字，英文尽量保单词）。 */
    private fun wrapped(paint: Paint, text: String): List<String> {
        if (text.isEmpty()) return listOf("")
        val out = ArrayList<String>()
        for (para in text.split('\n')) {
            if (para.isEmpty()) {
                out.add("")
                continue
            }
            val sb = StringBuilder()
            for (c in para) {
                if (paint.measureText(sb.toString() + c) > CONTENT_W) {
                    out.add(sb.toString())
                    sb.setLength(0)
                    if (c == ' ') continue
                }
                sb.append(c)
            }
            out.add(sb.toString())
        }
        return out
    }

    private fun lineHeight(l: Line) = (l.size * 1.42f).toInt().coerceAtLeast(1)

    /** 渲染为 1..N 张长图（单张高度不超过 [PAGE_MAX_HEIGHT]）。 */
    fun renderPages(archive: BookArchive, bookName: String, author: String, codex: BookCodex? = null): List<Bitmap> {
        val lines = buildLines(archive, bookName, author, codex)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }
        val heights = lines.map { l ->
            paint.textSize = l.size
            l.gap + wrapped(paint, l.text).size * lineHeight(l)
        }
        // 分页：按行累计高度切段（每页顶部/底部留白 + 多页时页脚区）
        val ranges = ArrayList<IntRange>()
        val budget = PAGE_MAX_HEIGHT - (PAD * 2).toInt() - 24 - FOOTER_RESERVE
        var start = 0
        while (start < lines.size) {
            var h = 0
            var end = start
            while (end < lines.size) {
                val lh = heights[end]
                if (end > start && h + lh > budget) break
                h += lh
                end++
            }
            if (end == start) end = start + 1
            ranges.add(start until end)
            start = end
        }
        if (ranges.isEmpty()) ranges.add(0 until 0)

        val accent = accentOf(archive)
        return ranges.mapIndexed { idx, range ->
            val pageLines = lines.subList(range.first, range.last + 1)
            val pageHeights = heights.subList(range.first, range.last + 1)
            val multi = ranges.size > 1
            val total = (PAD * 2 + 24f + pageHeights.sum() + if (multi) FOOTER_RESERVE.toFloat() else 0f)
                .toInt().coerceIn(1, PAGE_MAX_HEIGHT)
            val bmp = Bitmap.createBitmap(W, total, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val bg = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, W * 0.35f, total.toFloat(),
                    Color.rgb(30, 26, 44), Color.rgb(16, 14, 24),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, W.toFloat(), total.toFloat(), bg)
            // 顶部色晕
            val glow = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 0f, 560f,
                    accent, Color.TRANSPARENT,
                    Shader.TileMode.CLAMP,
                )
                alpha = 44
            }
            canvas.drawRect(0f, 0f, W.toFloat(), 560f, glow)

            val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }
            var y = PAD + 12f
            pageLines.forEachIndexed { li, l ->
                drawPaint.textSize = l.size
                drawPaint.color = l.color
                drawPaint.isFakeBoldText = l.bold
                y += l.gap
                for (wl in wrapped(drawPaint, l.text)) {
                    canvas.drawText(wl, PAD, y + l.size * 0.94f, drawPaint)
                    y += lineHeight(l)
                }
                // 第一页首行标题下分隔线
                if (idx == 0 && li == 0) {
                    val hl = Paint().apply {
                        color = accent
                        strokeWidth = 3f
                        alpha = 190
                    }
                    canvas.drawLine(PAD, y + 8f, W - PAD, y + 8f, hl)
                    y += 16f
                }
            }
            // 多页时页脚页码
            if (multi) {
                val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 28f
                    color = Color.rgb(150, 144, 166)
                    textAlign = Paint.Align.CENTER
                }
                canvas.drawText("${idx + 1} / ${ranges.size}", W / 2f, total - 22f, fp)
            }
            bmp
        }
    }

    /** 兼容旧调用：返回第一页（新代码请用 [renderPages]）。 */
    fun render(archive: BookArchive, bookName: String, author: String, codex: BookCodex? = null): Bitmap =
        renderPages(archive, bookName, author, codex).first()
}
