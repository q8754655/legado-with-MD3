package io.legado.app.feature.reader.theme

import android.content.Context
import com.google.gson.Gson
import splitties.init.appCtx

/**
 * 章首封面主题（阅读主题）：
 * 0 掌阅封面（原默认：首页整屏 + 章节右上角小封面卡）
 * 1 卷首画报（整幅封面画报 + 章节标题叠加）
 * 2 书脊页眉（左侧书脊小封面 + 章节标题页眉）
 * 3 封面暗纹（封面淡化为暗纹 + 标题浮于其上）
 * 4 卷首分隔页（小封面 + 章节号 + 分隔线）
 * 5 自定义（在 1~4 里选基底，叠加主色 / 标题开关 / 标题缩放 / 暗纹浓度）
 *
 * 支持全局默认 + 按书覆盖（按书记住）。
 */
object ReaderChapterTheme {
    const val STYLE_DEFAULT = 0
    const val STYLE_POSTER = 1
    const val STYLE_SPINE = 2
    const val STYLE_PATTERN = 3
    const val STYLE_DIVIDER = 4
    const val STYLE_CUSTOM = 5

    data class Config(
        val style: Int = STYLE_DEFAULT,
        /** 自定义主题的基底样式（1~4） */
        val customBase: Int = STYLE_POSTER,
        val accentArgb: Int = 0xFFB42318.toInt(),
        val showTitle: Boolean = true,
        /** 封面暗纹浓度（0.04~0.4） */
        val coverAlpha: Float = 0.16f,
        /** 封面圆角比例（相对宽度） */
        val coverRadius: Float = 0.06f,
        /** 标题字号缩放（0.8~1.4） */
        val titleScale: Float = 1f,
    ) {
        /** 实际绘制的基础样式 */
        val renderStyle: Int
            get() = when (style) {
                STYLE_CUSTOM -> customBase.coerceIn(STYLE_POSTER, STYLE_DIVIDER)
                in STYLE_DEFAULT..STYLE_DIVIDER -> style
                else -> STYLE_DEFAULT
            }

        /** 是否为用户自定义参数（非默认基底参数） */
        val isCustom: Boolean get() = style == STYLE_CUSTOM
    }

    data class StyleInfo(val style: Int, val title: String, val desc: String)

    val styles: List<StyleInfo> = listOf(
        StyleInfo(STYLE_DEFAULT, "掌阅封面", "首页整屏封面，章节右上角小封面卡"),
        StyleInfo(STYLE_POSTER, "卷首画报", "章节首页整幅封面画报，叠加章节标题"),
        StyleInfo(STYLE_SPINE, "书脊页眉", "左侧书脊式小封面，右侧章节标题页眉"),
        StyleInfo(STYLE_PATTERN, "封面暗纹", "封面淡化为暗纹铺底，标题浮于其上"),
        StyleInfo(STYLE_DIVIDER, "卷首分隔页", "小封面 + 章节号 + 分隔线，留白克制"),
    )

    val accentChoices: List<Pair<String, Int>> = listOf(
        "朱砂" to 0xFFB42318.toInt(),
        "琥珀" to 0xFFD97706.toInt(),
        "松绿" to 0xFF15803D.toInt(),
        "黛蓝" to 0xFF1D4ED8.toInt(),
        "紫檀" to 0xFF7C3AED.toInt(),
        "墨色" to 0xFF334155.toInt(),
    )

    private const val PREFS = "reader_chapter_theme_v1"
    private const val KEY_GLOBAL = "global"
    private const val KEY_BOOK_PREFIX = "book::"
    private val gson = Gson()

    private fun prefs() = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun decode(raw: String?): Config? = runCatching {
        if (raw.isNullOrBlank()) null else gson.fromJson(raw, Config::class.java)
    }.getOrNull()

    fun globalConfig(): Config = decode(prefs().getString(KEY_GLOBAL, null)) ?: Config()

    fun bookOverride(bookUrl: String?): Config? {
        if (bookUrl.isNullOrBlank()) return null
        return decode(prefs().getString(KEY_BOOK_PREFIX + bookUrl, null))
    }

    fun hasBookOverride(bookUrl: String?): Boolean =
        !bookUrl.isNullOrBlank() && prefs().contains(KEY_BOOK_PREFIX + bookUrl)

    fun current(bookUrl: String?): Config = bookOverride(bookUrl) ?: globalConfig()

    fun saveGlobal(config: Config) {
        prefs().edit().putString(KEY_GLOBAL, gson.toJson(config)).apply()
    }

    fun saveBook(bookUrl: String, config: Config) {
        prefs().edit().putString(KEY_BOOK_PREFIX + bookUrl, gson.toJson(config)).apply()
    }

    fun clearBookOverride(bookUrl: String?) {
        if (bookUrl.isNullOrBlank()) return
        prefs().edit().remove(KEY_BOOK_PREFIX + bookUrl).apply()
    }

    fun apply(bookUrl: String?, config: Config, perBook: Boolean) {
        if (perBook && !bookUrl.isNullOrBlank()) saveBook(bookUrl, config) else saveGlobal(config)
    }

    /** 主题指纹：参与排版环境键 / 缓存键计算，改动后触发重新排版。 */
    fun signature(bookUrl: String?): String {
        val c = current(bookUrl)
        return "ct:${c.style},${c.customBase},${c.accentArgb},${c.showTitle},${c.coverAlpha},${c.coverRadius},${c.titleScale}"
    }
}
