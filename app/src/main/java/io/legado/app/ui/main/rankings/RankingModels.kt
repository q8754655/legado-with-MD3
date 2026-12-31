package io.legado.app.ui.main.rankings

/** 书名归一化：去空白和标点，用于「是否已在书架」匹配。 */
fun rankShelfKey(name: String): String = name.trim().lowercase()
    .replace(Regex("[\\s\\p{Z}\\p{P}\\p{S}]"), "")

/** 榜单平台。配色沿用设计稿：起点红金、番茄橙、刺猬猫紫粉、飞卢黑金。 */
enum class RankingPlatform(
    val label: String,
    val accent: Long,
    val accentSoft: Long,
) {
    QIDIAN("起点", 0xFFB42318, 0xFFFFF1EF),
    FANQIE("番茄", 0xFFE86A17, 0xFFFFF4E8),
    CIWEIMIAO("刺猬猫", 0xFFC0267C, 0xFFFDF0F7),
    FEILU("飞卢", 0xFF1D2433, 0xFFFFF6DF),
}

data class RankChartSpec(
    val key: String,
    val title: String,
    val desc: String = "",
)

data class RankingCategory(
    val key: String,
    val title: String,
)

data class RankBookItem(
    val id: String,
    val platform: RankingPlatform,
    val name: String,
    val author: String,
    val cover: String = "",
    val intro: String = "",
    val category: String = "",
    val metricText: String = "",
    val metricValue: Long = 0L,
    val extra: String = "",
    val fromSource: Boolean = false,
    /** 来自书源探索时已带真实书源地址，可直接进详情。 */
    val resolvedBookUrl: String? = null,
    val resolvedOrigin: String? = null,
    val resolvedTocUrl: String? = null,
    /** 作者主页 ID（刺猬猫为 reader id，用于抓取作者头像；其它平台为空） */
    val authorUid: String = "",
    /** 解析结果的作者名与作者档案不完全一致（宽松匹配命中，如「云巅之游」↔「云巅之游鱼」），UI 需提示。 */
    val authorMismatch: Boolean = false,
)

data class RankingAuthor(
    val name: String,
    /** 荣誉徽章，如「白金作家」「大神作家」「2026 十二天王」 */
    val badge: String,
    val bio: String = "",
    val works: List<String> = emptyList(),
    val title: String = "",
    val year: Int? = null,
    val reason: String = "",
    /** 真人头像 URL（阅文作家主页头像）；为空或加载失败时回退首字渐变圆。 */
    val avatar: String = "",
    /** 作品附加信息（封面 / 直达书源）：聚合榜与可解析来源会附带，为空时按书名在线解析。 */
    val workItems: List<RankingAuthorWork> = emptyList(),
)

/** 作者作品附加信息：真实封面 + 书源定位（书源 URL 与原点一致时可直接进入书籍详情）。 */
data class RankingAuthorWork(
    val name: String,
    val cover: String = "",
    val bookUrl: String = "",
    val origin: String = "",
    val tocUrl: String = "",
)

/** 番茄「百万在读榜 / 十万在读榜」为全站跨分类自建精选，不按分类请求与缓存。 */
fun isFanqieReadMilestoneChart(platform: RankingPlatform, chart: String): Boolean =
    platform == RankingPlatform.FANQIE && (chart == "million" || chart == "hundredk")

data class RankingAuthorBoard(
    val key: String,
    val title: String,
    val subtitle: String,
    val authors: List<RankingAuthor>,
    /** 专题页主视觉简介 */
    val description: String = "",
    /** 主视觉渐变起始色（ARGB） */
    val accent: Long = 0xFF8E1B12,
    /** 主视觉渐变结束色（ARGB） */
    val accentEnd: Long = 0xFFE8A33A,
    /** 主视觉顶部小字标签，如「殿堂作家」「年度评选」 */
    val badgeLabel: String = "",
    /** 榜单页脚说明；为空时使用默认文案 */
    val footer: String = "",
)

data class AnnualEdition(
    val year: Int,
    val title: String,
    val authors: List<RankingAuthor>,
)

sealed interface RankingUiState {
    data class Loading(val platform: RankingPlatform, val chart: String) : RankingUiState
    data class Content(
        val platform: RankingPlatform,
        val chart: String,
        val category: String,
        val items: List<RankBookItem>,
        val updatedAt: Long,
        val fromSourceFallback: Boolean = false,
        val stale: Boolean = false,
        val gender: String = "",
    ) : RankingUiState

    data class Error(
        val platform: RankingPlatform,
        val chart: String,
        val message: String,
    ) : RankingUiState
}
