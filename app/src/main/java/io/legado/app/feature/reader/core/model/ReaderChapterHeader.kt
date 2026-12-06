package io.legado.app.feature.reader.core.model

import androidx.compose.runtime.Stable

/**
 * 章首页封面卡：每章第一页浮在页面上的"书籍封面 + 徽章(书名/作者)"。
 * 作为 [ReaderPageDecoration.chapterHeader] 挂在页装饰上，翻页换 decoration 即自动消失，
 * 不参与正文排版、不改变分页/进度。
 */
@Stable
data class ReaderChapterHeader(
    val coverSource: String,
    val title: String,
    val author: String,
    /** 卡片在页面中的外接矩形（px），绘制与点击都用它。 */
    val leftPx: Float,
    val topPx: Float,
    val widthPx: Float,
    val heightPx: Float,
    /** 主体文字颜色（跟随阅读主题），ARGB。 */
    val textColorArgb: Int,
    /** 文字描边色（取背景色，保证深浅背景下都可读），ARGB。 */
    val strokeColorArgb: Int,
)
