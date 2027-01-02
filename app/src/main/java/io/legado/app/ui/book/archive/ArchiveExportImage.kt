package io.legado.app.ui.book.archive

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import io.legado.app.domain.model.BookArchive

/**
 * 伴读档案导出长图：把 Markdown 版档案内容排成一张手机长图（纯 Canvas，无 Compose 依赖）。
 * 内容复用 ArchiveExport.toMarkdown 的输出，按行给样式（#/##/###/引用/列表分级）。
 */
internal object ArchiveExportImage {

    private const val W = 1080
    private const val PAD = 64f
    private const val CONTENT_W = W - PAD * 2

    private data class Line(val text: String, val size: Float, val color: Int, val bold: Boolean = false, val gap: Int = 8)

    private fun accentOf(archive: BookArchive): Int {
        val hue = archive.theme.hue.toFloat().coerceIn(0f, 360f)
        return Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.88f))
    }

    private fun stripMd(s: String): String =
        s.replace("**", "").replace("__", "").replace("`", "")

    private fun buildLines(archive: BookArchive, bookName: String, author: String): List<Line> {
        val md = ArchiveExport.toMarkdown(archive, bookName, author)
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

    fun render(archive: BookArchive, bookName: String, author: String): Bitmap {
        val lines = buildLines(archive, bookName, author)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }

        fun lineHeight(l: Line) = (l.size * 1.42f).toInt().coerceAtLeast(1)
        val heights = lines.map { l ->
            paint.textSize = l.size
            l.gap + wrapped(paint, l.text).size * lineHeight(l)
        }
        val total = (PAD * 2 + 24f + heights.sum()).coerceAtMost(24000f).toInt()

        val bmp = Bitmap.createBitmap(W, total, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val accent = accentOf(archive)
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

        var y = PAD + 12f
        lines.forEachIndexed { idx, l ->
            paint.textSize = l.size
            paint.color = l.color
            paint.isFakeBoldText = l.bold
            y += l.gap
            for (wl in wrapped(paint, l.text)) {
                canvas.drawText(wl, PAD, y + l.size * 0.94f, paint)
                y += lineHeight(l)
            }
            if (idx == 0) {
                // 标题下分隔线
                val hl = Paint().apply {
                    color = accent
                    strokeWidth = 3f
                    alpha = 190
                }
                canvas.drawLine(PAD, y + 8f, W - PAD, y + 8f, hl)
                y += 16f
            }
        }
        return bmp
    }
}
