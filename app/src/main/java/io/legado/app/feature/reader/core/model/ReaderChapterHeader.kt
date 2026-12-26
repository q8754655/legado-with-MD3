package io.legado.app.feature.reader.core.model

import androidx.compose.runtime.Stable

/**
 * 章首封面：全书首页整屏铺满，其余章首为右上角小卡（掌阅风格）。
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
    /** 全书首页：封面铺满整屏（无圆角、盖住正文/页眉页脚）；章首小卡为 false。 */
    val fullScreen: Boolean = false,
    /**
     * 全书首页整屏封面铺底用的主色（由封面主色在生成 decoration 时预算好，
     * 不要把封面解码拖到绘制帧里做）。0 表示用默认深灰。
     */
    val fullScreenBackdropColorArgb: Int = 0,
    /** 主题样式（见 ReaderChapterTheme：0 掌阅封面 / 1 画报 / 2 书脊 / 3 暗纹 / 4 分隔页） */
    val style: Int = 0,
    /** 当前章序号（用于「第 N 章」标签） */
    val chapterIndex: Int = 0,
    /** 当前章标题 */
    val chapterTitle: String = "",
    /** 主题主色 */
    val accentArgb: Int = 0xFFB42318.toInt(),
    /** 正文文字色（暗纹 / 书脊 / 分隔页的标题取色） */
    val titleColorArgb: Int = 0,
    /** 是否绘制章节标题*/
    val showTitle: Boolean = true,
    /** 暗纹浓度 */
    val coverAlpha: Float = 0.16f,
    /** 封面圆角比例（相对宽度） */
    val coverRadiusRatio: Float = 0.06f,
    /** 标题字号缩放 */
    val titleScale: Float = 1f,
    /** 所属书籍 bookUrl（用于封面持久缓存的本书别名键） */
    val bookUrl: String? = null,
    /** 所属书籍书源 origin（网络封面走书源规则解析时用） */
    val sourceOrigin: String? = null,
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
