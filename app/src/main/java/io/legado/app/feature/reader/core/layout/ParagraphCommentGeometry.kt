package io.legado.app.feature.reader.core.layout

import kotlin.math.max

/**
 * 段末本章说气泡的几何（测量侧与绘制侧共用同一组比例，保证量出来的宽度就是画出来的宽度）。
 * 全部以「正文字号 fontSizePx」为基准，随字号自动缩放。
 */
object ParagraphCommentGeometry {
    /** 胶囊高 = 字号 × 1.22。 */
    const val HEIGHT_RATIO = 1.22f

    /** 数字字号 = 字号 × 0.62。 */
    const val TEXT_SCALE = 0.62f

    /** 左右内边距 = 胶囊高 × 0.34。 */
    const val PAD_RATIO = 0.34f

    fun label(count: Int): String = if (count > 99) "99+" else count.toString()

    fun heightPx(fontSizePx: Float): Float = fontSizePx * HEIGHT_RATIO

    fun widthPx(fontSizePx: Float, textWidthPx: Float): Float {
        val h = heightPx(fontSizePx)
        return max(h, textWidthPx + h * PAD_RATIO * 2f)
    }
}
