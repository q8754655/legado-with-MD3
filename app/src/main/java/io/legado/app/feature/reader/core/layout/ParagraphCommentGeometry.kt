package io.legado.app.feature.reader.core.layout

/**
 * 段末本章说气泡的几何（测量侧与绘制侧共用同一组比例，保证量出来的宽度就是画出来的宽度）。
 * 全部以「正文字号 fontSizePx」为基准，随字号自动缩放。
 *
 * 尺寸恒定：无论该段有 1 条还是 99+ 条评论，气泡宽高都一样（不随位数变宽），
 * 整页看下来节奏统一不累眼；数字太多时由绘制侧自动缩字号塞进同一尺寸内。
 */
object ParagraphCommentGeometry {
    /** 胶囊高 = 字号 × 1.06（比正文行略矮，像角标而不是正文方块）。 */
    const val HEIGHT_RATIO = 1.06f

    /** 胶囊宽 = 字号 × 1.46（固定宽度，约等于高 × 1.38，能容下两位数字）。 */
    const val WIDTH_RATIO = 1.46f

    /** 数字字号 = 字号 × 0.58。 */
    const val TEXT_SCALE = 0.58f

    /** 左右内边距 = 胶囊高 × 0.40。 */
    const val PAD_RATIO = 0.40f

    /** 绘制侧数字左右最小留白 = 胶囊高 × 0.24。 */
    const val TEXT_PAD_RATIO = 0.24f

    /**
     * 气泡在行盒内的上提比例：0.5 为垂直居中，越大越靠上（像段落的角标）。
     * 实际 top 偏移 = (行高 − 气泡高) × LIFT_RATIO。
     */
    const val LIFT_RATIO = 0.78f

    fun label(count: Int): String = if (count > 99) "99+" else count.toString()

    fun heightPx(fontSizePx: Float): Float = fontSizePx * HEIGHT_RATIO

    /** 固定宽度：与评论条数无关，整页气泡尺寸一致。 */
    fun widthPx(fontSizePx: Float): Float = fontSizePx * WIDTH_RATIO
}
