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
)

data class RankingAuthorBoard(
    val key: String,
    val title: String,
    val subtitle: String,
    val authors: List<RankingAuthor>,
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
    ) : RankingUiState

    data class Error(
        val platform: RankingPlatform,
        val chart: String,
        val message: String,
    ) : RankingUiState
}
