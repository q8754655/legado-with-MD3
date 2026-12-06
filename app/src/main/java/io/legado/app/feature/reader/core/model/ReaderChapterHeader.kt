package io.legado.app.feature.reader.core.model

import androidx.compose.runtime.Stable

/**
 * 章首页封面（掌阅风格）：右上角封面图，正文从封面下方开始。
 * 挂在 [ReaderPageDecoration.chapterHeader] 上，翻页换 decoration 即自动消失。
 * 几何由 companion 集中计算，分页侧用它预留第一页顶部空间，绘制侧用它定位封面。
 */
@Stable
data class ReaderChapterHeader(
    val coverSource: String,
    val leftPx: Float,
    val topPx: Float,
    val widthPx: Float,
    val heightPx: Float,
) {
    companion object {
        /** 封面宽度占正文区宽度的比例。 */
        const val COVER_WIDTH_RATIO = 0.44f
        /** 封面高宽比（约 4:3 竖版封面）。 */
        const val COVER_ASPECT = 1.3f
        /** 封面到正文的垂直间隙（dp）。 */
        const val GAP_DP = 14f
        /** 封面距内容区顶部的偏移（dp）。 */
        const val TOP_OFFSET_DP = 2f

        fun coverWidthPx(contentWidthPx: Float): Float = contentWidthPx * COVER_WIDTH_RATIO
        fun coverHeightPx(contentWidthPx: Float): Float = coverWidthPx(contentWidthPx) * COVER_ASPECT
        /** 第一页正文起始需要下移的总高度（px）。 */
        fun topInsetPx(contentWidthPx: Float, density: Float): Float =
            TOP_OFFSET_DP * density + coverHeightPx(contentWidthPx) + GAP_DP * density
    }
}
