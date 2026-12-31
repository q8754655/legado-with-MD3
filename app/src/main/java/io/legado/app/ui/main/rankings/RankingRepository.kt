package io.legado.app.ui.main.rankings

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.SearchBook
import io.legado.app.data.repository.BookSourceRepository
import io.legado.app.model.webBook.WebBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import splitties.init.appCtx

data class RankFetchResult(
    val items: List<RankBookItem>,
    val updatedAt: Long,
    val fromSource: Boolean = false,
    val stale: Boolean = false,
)

data class RankSourceRank(
    val sourceUrl: String,
    val sourceName: String,
    val exploreTitle: String,
    val exploreUrl: String,
)

/**
 * 四家平台官方公开榜单抓取 + 10 分钟缓存 + 书源发现榜兜底。
 * 只使用各站公开页面/公开接口，不伪造数据；拿不到就按失败返回。
 */
class RankingRepository(
    private val bookSourceRepository: BookSourceRepository,
) {
    private val appContext = appCtx.applicationContext
    private val prefs = appContext.getSharedPreferences("ranking_cache_v1", Context.MODE_PRIVATE)
    private val gson = Gson()

    private val cookieJar = object : CookieJar {
        private val store = HashMap<String, MutableList<Cookie>>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = store.getOrPut(url.host) { mutableListOf() }
            cookies.forEach { c ->
                list.removeAll { it.name == c.name }
                list.add(c)
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            store[url.host].orEmpty().filter { it.expiresAt > System.currentTimeMillis() }

        /** 站点用 JS 下发校验 cookie（如飞卢 C3VK）时手动写入。 */
        fun put(host: String, cookie: Cookie) {
            val list = store.getOrPut(host) { mutableListOf() }
            list.removeAll { it.name == cookie.name }
            list.add(cookie)
        }
    }

    private val client = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(9, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val csrfAt = AtomicLong(0L)

    companion object {
        const val CACHE_TTL_MS = 10L * 60L * 1000L
        private const val SOURCE_TIMEOUT_MS = 6000L
        private const val TOTAL_TIMEOUT_MS = 9000L
        private const val EXTRA_WINDOW_MS = 600L
        private const val MAX_RESOLVE_CANDIDATES = 8
        private const val PLATFORM_BOOST = 10000f
        private const val RESOLVE_CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000L
        private const val MIN_MATCH_SCORE = 70
        private const val CW_SOURCE_URL = "https://www.ciweimao.com#内置"
        private const val QIDIAN_SOURCE_URL = "https://xdian.com#内置"
        private const val FANQIE_SOURCE_URL = "https://fanqienovel.com#内置"
        private const val FEILU_SOURCE_URL = "https://wap.faloo.com#内置"
        private const val CW_PAGED_PAGES = 15
        private const val CW_TARGET_COUNT = 120
        private const val CW_WORKS_TTL_MS = 24L * 60 * 60 * 1000L
        const val UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }

    // ---------------- 榜型 / 分类定义 ----------------

    fun charts(platform: RankingPlatform): List<RankChartSpec> = when (platform) {
        RankingPlatform.QIDIAN -> listOf(
            RankChartSpec("yuepiao", "月票榜", "官方 100 位 · 按当月月票数排序"),
            RankChartSpec("hotsales", "畅销榜", "官方 100 位 · 按销售热度排序"),
            RankChartSpec("readindex", "阅读榜", "官方 100 位 · 按阅读指数排序"),
            RankChartSpec("rec", "推荐榜", "官方 100 位 · 按读者推荐排序"),
            RankChartSpec("collect", "收藏榜", "官方 100 位 · 按收藏量排序"),
            RankChartSpec("newbook", "新书榜", "官方 100 位 · 新书人气排序"),
            RankChartSpec("update", "更新榜", "官方 100 位 · 按更新活跃度排序"),
            RankChartSpec("newfans", "书友榜", "官方 100 位 · 按新增书友排序"),
        )

        RankingPlatform.FANQIE -> listOf(
            RankChartSpec("reading", "阅读榜", "番茄官方原创榜 · 每分类 100 位"),
            RankChartSpec("newbook", "新书榜", "番茄官方原创榜 · 每分类 100 位"),
            RankChartSpec("hundredk", "十万在读榜", "自建精选 · 在读≥10 万"),
            RankChartSpec("million", "百万在读榜", "自建精选 · 在读≥100 万"),
        )

        RankingPlatform.CIWEIMIAO -> listOf(
            RankChartSpec("no-vip-click", "点击榜", "官方榜 · 周点击 · 150 位"),
            RankChartSpec("yp", "月票榜", "官方榜 · 当月月票 · 150 位"),
            RankChartSpec("recommend", "推荐榜", "官方榜 · 编辑与读者推荐 · 150 位"),
            RankChartSpec("favor", "收藏榜", "官方榜 · 收藏量 · 150 位"),
            RankChartSpec("blade", "刀片榜", "官方榜 · 刀片数 · 150 位"),
            RankChartSpec("buy", "订阅榜", "官方榜 · 订阅热度 · 150 位"),
            RankChartSpec("tsukkomi", "吐槽榜", "官方榜 · 吐槽热度 · 150 位"),
            RankChartSpec("get-update-most-week", "更新榜", "官方榜 · 周更新活跃 · 150 位"),
            RankChartSpec("yp_new", "新书榜", "官方榜 · 新书月票 · 150 位"),
        )

        RankingPlatform.FEILU -> listOf(
            RankChartSpec("yuepiao", "月票榜", "飞卢官方榜 · 前 100 位"),
            RankChartSpec("dashang", "打赏榜", "飞卢官方榜 · 前 100 位"),
            RankChartSpec("xinshu_pk", "新书PK榜", "飞卢官方榜 · 前 100 位"),
            RankChartSpec("cuigeng", "催更榜", "飞卢官方榜 · 前 100 位"),
            RankChartSpec("click", "月点击榜", "飞卢官方榜 · 前 100 位"),
            RankChartSpec("favor", "收藏榜", "飞卢官方榜 · 前 100 位"),
            RankChartSpec("flower", "鲜花榜", "飞卢官方榜 · 前 100 位"),
            RankChartSpec("update", "更新榜", "飞卢官方榜 · 前 100 位"),
        )
    }

    /** 飞卢官方完整榜单页的路径前缀（分页格式 {base}_{page}.html，每页 30 条）。 */
    private val feiluChartBases = mapOf(
        "yuepiao" to "y_0_0_0_0_3_15",
        "dashang" to "y_0_0_0_0_8_17",
        "xinshu_pk" to "y_0_0_0_0_3_66",
        "cuigeng" to "y_0_0_0_0_0_19",
        "click" to "y_0_0_0_0_0_2",
        "favor" to "y_0_0_0_0_0_7",
        "flower" to "y_0_0_0_0_0_4",
        "update" to "y_0_0_0_0_0_12",
    )

    private val fanqieFallbackCategories = listOf(
        RankingCategory("261", "都市日常"),
        RankingCategory("1141", "西方奇幻"),
        RankingCategory("1140", "东方仙侠"),
        RankingCategory("8", "科幻末世"),
        RankingCategory("124", "都市修真"),
        RankingCategory("1014", "都市高武"),
        RankingCategory("273", "历史古代"),
        RankingCategory("27", "战神赘婿"),
        RankingCategory("257", "玄幻脑洞"),
        RankingCategory("539", "悬疑脑洞"),
    )

    // 起点题材分类（key = 官方 catId；"" = 全站）。男频/女频的 catId 体系不同，按 gender 取对应表。
    private val qidianMaleCategories = listOf(
        RankingCategory("", "全部"),
        RankingCategory("21", "玄幻"),
        RankingCategory("1", "奇幻"),
        RankingCategory("2", "武侠"),
        RankingCategory("22", "仙侠"),
        RankingCategory("4", "都市"),
        RankingCategory("15", "现实"),
        RankingCategory("6", "军事"),
        RankingCategory("5", "历史"),
        RankingCategory("7", "游戏"),
        RankingCategory("8", "体育"),
        RankingCategory("9", "科幻"),
        RankingCategory("10", "悬疑灵异"),
        RankingCategory("12", "轻小说"),
        RankingCategory("20109", "诸天无限"),
    )

    private val qidianFemaleCategories = listOf(
        RankingCategory("", "全部"),
        RankingCategory("80", "古代言情"),
        RankingCategory("81", "仙侠奇缘"),
        RankingCategory("82", "现代言情"),
        RankingCategory("83", "浪漫青春"),
        RankingCategory("84", "玄幻言情"),
        RankingCategory("85", "悬疑推理"),
        RankingCategory("86", "科幻空间"),
        RankingCategory("88", "游戏竞技"),
    )

    // 刺猬猫官方书库分类（key = 官方分类 id；"" = 全部）
    private val ciweimaoCategories = listOf(
        RankingCategory("", "全部"),
        RankingCategory("27", "都市青春"),
        RankingCategory("8", "玄幻奇幻"),
        RankingCategory("10", "动漫穿越"),
        RankingCategory("1", "灵异未知"),
        RankingCategory("30", "历史军事"),
        RankingCategory("7", "推理灵异"),
        RankingCategory("6", "科幻无限"),
        RankingCategory("3", "游戏竞技"),
        RankingCategory("5", "仙侠武侠"),
        RankingCategory("29", "超现实都市"),
        RankingCategory("24", "免费同人"),
        RankingCategory("11", "女频"),
    )

    // 飞卢官方书库分类（key = 官方分类 id；"" = 全部）
    private val feiluCategories = listOf(
        RankingCategory("", "全部"),
        RankingCategory("1", "玄幻奇幻"),
        RankingCategory("6", "武侠仙侠"),
        RankingCategory("4", "都市言情"),
        RankingCategory("3", "军事历史"),
        RankingCategory("2", "科幻网游"),
        RankingCategory("5", "恐怖灵异"),
        RankingCategory("7", "青春校园"),
        RankingCategory("97", "轻小说"),
        RankingCategory("44", "同人小说"),
        RankingCategory("54", "女生小说"),
        RankingCategory("9", "短篇其他"),
    )

    suspend fun categories(platform: RankingPlatform, gender: String): List<RankingCategory> =
        withContext(Dispatchers.IO) {
            when (platform) {
                RankingPlatform.QIDIAN ->
                    if (gender == "female") qidianFemaleCategories else qidianMaleCategories
                RankingPlatform.FANQIE -> loadFanqieCategories(gender)
                RankingPlatform.CIWEIMIAO -> ciweimaoCategories
                RankingPlatform.FEILU -> feiluCategories
            }
        }

    private suspend fun loadFanqieCategories(gender: String): List<RankingCategory> {
        val cacheKey = "fanqie_cats_$gender"
        prefs.getString(cacheKey, null)?.let { raw ->
            val ts = prefs.getLong("${cacheKey}_at", 0L)
            if (System.currentTimeMillis() - ts < 7L * 24 * 3600 * 1000) {
                runCatching {
                    return gson.fromJson(raw, Array<RankingCategory>::class.java).toList()
                }
            }
        }
        val fetched = runCatching {
            val body = getText(
                "https://fanqienovel.com/api/config/list?config_key=serial_rank_category_list_common",
                UA_DESKTOP,
                referer = "https://fanqienovel.com/",
            )
            val root = JsonParser.parseString(body).asJsonObject
            val list = root["data"].asJsonObject["list"].asJsonArray
            val group = if (gender == "female") "female" else "male"
            list.mapNotNull { el ->
                val o = el.asJsonObject
                val groups = o["group"].asJsonArray.map { it.asString }
                if (group in groups) {
                    RankingCategory(o["id"].asString, o["name"].asString)
                } else null
            }
        }.getOrNull()
        if (!fetched.isNullOrEmpty()) {
            prefs.edit()
                .putString(cacheKey, gson.toJson(fetched))
                .putLong("${cacheKey}_at", System.currentTimeMillis())
                .apply()
            return fetched
        }
        return fanqieFallbackCategories
    }

    // ---------------- 缓存 + 入口 ----------------

    private fun cacheKey(platform: RankingPlatform, chart: String, category: String, gender: String) =
        "c3|${platform.name}|$chart|$category|$gender"

    suspend fun fetch(
        platform: RankingPlatform,
        chart: String,
        category: String,
        gender: String,
        force: Boolean = false,
    ): RankFetchResult = withContext(Dispatchers.IO) {
        // 番茄「百万在读榜 / 十万在读榜」为全站跨分类精选（自建榜），不按分类缓存/请求
        val isAggregate = isFanqieReadMilestoneChart(platform, chart)
        val effCategory = if (isAggregate) "" else category
        val key = cacheKey(platform, chart, effCategory, gender)
        val cachedRaw = prefs.getString(key, null)
        val cachedAt = prefs.getLong("${key}_at", 0L)
        val cached = cachedRaw?.let {
            runCatching { gson.fromJson(it, RankFetchResult::class.java) }.getOrNull()
        }
        val fresh = cached != null && System.currentTimeMillis() - cachedAt < CACHE_TTL_MS
        if (fresh && !force) return@withContext cached!!.copy(updatedAt = cachedAt)

        val remote = runCatching {
            fetchRemote(platform, chart, effCategory, gender)
        }
        // 番茄在读里程碑榜「没有达到门槛的作品」是合法空结果（如女频），走空态而不是报错
        val result = remote.getOrNull()?.takeIf { it.items.isNotEmpty() || isAggregate }
        if (result != null) {
            val saved = result.copy(updatedAt = System.currentTimeMillis())
            prefs.edit()
                .putString(key, gson.toJson(saved))
                .putLong("${key}_at", saved.updatedAt)
                .apply()
            return@withContext saved
        }
        // 网络失败：先尝试书源发现榜兜底（仅起点）
        if (platform == RankingPlatform.QIDIAN) {
            val fallback = runCatching { fetchFromBookSource(chart) }.getOrNull()
            if (!fallback.isNullOrEmpty()) {
                return@withContext RankFetchResult(
                    items = fallback,
                    updatedAt = System.currentTimeMillis(),
                    fromSource = true,
                    stale = false,
                )
            }
        }
        if (cached != null) {
            return@withContext cached.copy(updatedAt = cachedAt, stale = true)
        }
        val err = remote.exceptionOrNull()
        throw IllegalStateException(err?.message ?: "榜单加载失败，请检查网络或稍后重试")
    }

    private suspend fun fetchRemote(
        platform: RankingPlatform,
        chart: String,
        category: String,
        gender: String,
    ): RankFetchResult {
        val items = when (platform) {
            RankingPlatform.QIDIAN -> fetchQidian(chart, gender, category)
            RankingPlatform.FANQIE -> fetchFanqie(chart, category, gender)
            RankingPlatform.CIWEIMIAO -> fetchCiweimao(chart, category)
            RankingPlatform.FEILU -> fetchFeilu(chart, category)
        }
        return RankFetchResult(items = items, updatedAt = System.currentTimeMillis())
    }

    // ---------------- HTTP helpers ----------------

    private fun getText(
        url: String,
        ua: String,
        referer: String? = null,
        charset: Charset? = null,
        headers: Map<String, String> = emptyMap(),
    ): String {
        var attempt = 0
        while (true) {
            val builder = Request.Builder().url(url).header("User-Agent", ua)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
            headers.forEach { (k, v) -> builder.header(k, v) }
            if (!referer.isNullOrBlank()) builder.header("Referer", referer)
            val text = client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                String(bytes, charset ?: Charsets.UTF_8)
            }
            // 飞卢等站点首次请求返回 JS 挑战页：document.cookie="C3VK=xxx; max-age=300"，
            // 带上该 cookie 重发一次即可拿到正常页面。
            if (attempt == 0 && text.length < 2048 && text.contains("C3VK=") &&
                (text.contains("document.cookie") || text.contains("window.open"))
            ) {
                val token = Regex("C3VK=([0-9A-Za-z]{4,})").find(text)?.groupValues?.get(1)
                val httpUrl = url.toHttpUrlOrNull()
                if (!token.isNullOrBlank() && httpUrl != null) {
                    cookieJar.put(
                        httpUrl.host,
                        Cookie.Builder()
                            .name("C3VK").value(token)
                            .domain(httpUrl.host).path("/")
                            .expiresAt(System.currentTimeMillis() + 300_000L)
                            .build()
                    )
                    attempt++
                    continue
                }
            }
            return text
        }
    }

    // ---------------- 起点 ----------------

    private fun ensureQidianCsrf(): String {
        val cached = cookieJar.loadForRequest("https://m.qidian.com/".toHttpUrlOrNull()!!)
            .firstOrNull { it.name == "_csrfToken" }?.value
        if (!cached.isNullOrBlank() && System.currentTimeMillis() - csrfAt.get() < 30 * 60 * 1000L) {
            return cached
        }
        runCatching {
            getText("https://m.qidian.com/rank/yuepiao/", UA_MOBILE, referer = "https://m.qidian.com/")
        }
        val token = cookieJar.loadForRequest("https://m.qidian.com/".toHttpUrlOrNull()!!)
            .firstOrNull { it.name == "_csrfToken" }?.value.orEmpty()
        if (token.isNotBlank()) csrfAt.set(System.currentTimeMillis())
        return token
    }

    private fun fetchQidian(chart: String, gender: String, category: String = ""): List<RankBookItem> {
        val endpoint = "${chart}list"
        val csrf = ensureQidianCsrf()
        val g = if (gender == "female") "female" else "male"
        // 题材分类：key 即官方 catId，空 / 非数字为全站（-1）
        val catId = category.trim().toLongOrNull()?.takeIf { it > 0 } ?: -1L
        // 起点官方榜单每页 20 条，接口支持 pageSize=100：一次拉取官方完整 100 位
        val url = "https://m.qidian.com/majax/rank/$endpoint?gender=$g&catId=$catId&pageNum=1&pageSize=100&_csrfToken=$csrf"
        val body = getText(url, UA_MOBILE, referer = "https://m.qidian.com/rank/")
        val root = JsonParser.parseString(body).asJsonObject
        val data = root["data"]?.asJsonObject ?: error("起点接口无数据")
        val records = data["records"]?.asJsonArray ?: error("起点接口响应异常")
        return records.take(100).mapNotNull { el ->
            val o = el.asJsonObject
            val bid = o.s("bid")
            if (bid.isBlank()) return@mapNotNull null
            val cnt = o.s("cnt")
            val rankCnt = o.s("rankCnt")
            RankBookItem(
                id = "qidian:$bid",
                platform = RankingPlatform.QIDIAN,
                name = o.s("bName"),
                author = o.s("bAuth"),
                cover = "https://bookcover.yuewen.com/qdbimg/349573/$bid/180",
                intro = o.s("desc"),
                category = listOf(o.s("cat"), o.s("subCat")).filter { it.isNotBlank() }.joinToString("·"),
                metricText = rankCnt,
                metricValue = parseMetric(rankCnt),
                extra = cnt,
            )
        }
    }

    private fun com.google.gson.JsonObject.s(name: String): String =
        get(name)?.takeIf { !it.isJsonNull }?.asString.orEmpty()

    // ---------------- 番茄 ----------------

    /**
     * 番茄封面域名规范化：
     * - 搜索接口下发的 p*-tt.bytecdn.cn 已被官方标记 domain forbidden（HTTP 403），
     *   换成不带签名的 p3-novel.byteimg.com 同路径稳定返回图片（实测 200）；
     * - 榜单接口的签名 URL（p*-reading-sign.fqnovelpic.com?...x-signature）会随 x-expires 过期，
     *   去 query 后同路径在 p3-novel.byteimg.com 同样可用，统一归一避免缓存过期后封面失效。
     */
    private fun normalizeFanqieCover(url: String): String {
        val raw = url.trim()
        if (raw.isEmpty()) return ""
        val full = if (raw.startsWith("//")) "https:$raw" else raw
        val host = Regex("^https?://([^/]+)/").find(full)?.groupValues?.get(1) ?: return full
        val fanqieHost = host.endsWith("byteimg.com") || host.endsWith("bytecdn.cn") || host.endsWith("fqnovelpic.com")
        if (!fanqieHost) return full
        val path = full.substringAfter("://").substringAfter("/").substringBefore("?")
        if (path.isBlank()) return full
        return "https://p3-novel.byteimg.com/$path"
    }

    private suspend fun fetchFanqie(chart: String, category: String, gender: String): List<RankBookItem> {
        val g = if (gender == "female") "2" else "1"
        val mold = if (chart == "newbook") "1" else "2"

        suspend fun fetchCategoryItems(catId: String): List<RankBookItem> {
            val out = mutableListOf<RankBookItem>()
            // 接口支持 limit=100：一次请求取完整榜（total_num=100），比 20 条/页 ×5 次大幅减少请求量
            var offset = 0
            while (offset < 300) {
                val url = "https://fanqienovel.com/api/rank/category/list?app_id=1967&rank_list_type=3" +
                        "&offset=$offset&limit=100&rank_version=&category_id=$catId&gender=$g&rankMold=$mold"
                var list: com.google.gson.JsonArray? = null
                var lastErr: String? = null
                // 单页失败重试一次（番茄接口偶发空响应/444 限流）
                for (tryIdx in 0..1) {
                    val r = runCatching {
                        getText(url, UA_DESKTOP, referer = "https://fanqienovel.com/rank/")
                    }
                    val body = r.getOrNull()
                    if (body.isNullOrBlank()) {
                        val ex = r.exceptionOrNull()
                        val raw = ex?.message.orEmpty()
                        lastErr = if (ex == null) {
                            "响应为空"
                        } else if (raw.contains("444")) {
                            "番茄访问频率受限（HTTP 444），请稍后重试"
                        } else {
                            "请求失败：${raw.ifBlank { ex.javaClass.simpleName }}"
                        }
                    } else {
                        val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
                        if (root == null) {
                            lastErr = "解析失败：${body.take(60)}"
                        } else {
                            val code = root.get("code")?.takeIf { !it.isJsonNull }?.asInt ?: -1
                            if (code != 0) {
                                lastErr = "接口返回 code=$code"
                            } else {
                                list = root["data"]?.takeIf { it.isJsonObject }?.asJsonObject
                                    ?.get("book_list")?.takeIf { it.isJsonArray }?.asJsonArray
                                if (list != null) break
                                lastErr = "响应缺少 book_list"
                            }
                        }
                    }
                    if (tryIdx == 0) kotlinx.coroutines.delay(400)
                }
                if (list == null) {
                    if (offset == 0) throw IllegalStateException(lastErr ?: "番茄榜单接口异常")
                    break
                }
                if (list.size() == 0) break
                list.forEach { el ->
                    val o = runCatching { el.asJsonObject }.getOrNull() ?: return@forEach
                    val id = o.s("bookId")
                    if (id.isBlank()) return@forEach
                    val readRaw = o.s("read_count").ifBlank { o.s("readCount") }
                    val read = parseCount(readRaw)
                    val words = o.s("wordNumber").toLongOrNull() ?: 0L
                    out.add(
                        RankBookItem(
                            id = "fanqie:$id",
                            platform = RankingPlatform.FANQIE,
                            name = o.s("bookName"),
                            author = o.s("author"),
                            cover = normalizeFanqieCover(o.s("thumbUri")),
                            intro = o.s("abstract"),
                            category = "",
                            metricText = formatReadCount(read),
                            metricValue = read,
                            extra = if (words > 0) formatWordCount(words) else "",
                        )
                    )
                }
                if (list.size() < 100) break
                offset += 100
            }
            return out
        }

        val minRead = when (chart) {
            "million" -> 1_000_000L
            "hundredk" -> 100_000L
            else -> null
        }
        if (minRead != null) {
            // 百万 / 十万在读榜为全站自建精选：扫当前性别全部分类（并发 6），汇总在读达标作品按在读降序
            val cats = loadFanqieCategories(if (gender == "female") "female" else "male")
                .map { it.key }.ifEmpty { listOf(category.ifBlank { "261" }) }
            val sem = Semaphore(6)
            val failures = java.util.concurrent.CopyOnWriteArrayList<String>()
            val all = coroutineScope {
                cats.map { catId ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            runCatching { fetchCategoryItems(catId) }
                                .onFailure { failures.add(it.message ?: it.javaClass.simpleName) }
                                .getOrDefault(emptyList())
                        }
                    }
                }.awaitAll().flatten()
            }
            val picked = all.filter { it.metricValue >= minRead }
                .distinctBy { it.id }
                .sortedByDescending { it.metricValue }
                .take(100)
            // 全部分类都失败（异常）→ 抛出真实原因，避免误显示“没有达标作品”
            if (picked.isEmpty() && all.isEmpty() && failures.isNotEmpty()) {
                throw IllegalStateException(failures.first())
            }
            return deobfuscateFanqie(picked)
        }
        val raw = fetchCategoryItems(category.ifBlank { "261" })
        return deobfuscateFanqie(raw.take(100))
    }

    private val fanqieCache by lazy {
        appContext.getSharedPreferences("fanqie_book_cache_v1", Context.MODE_PRIVATE)
    }

    private fun hasPua(text: String): Boolean = text.any { it.code in 0xE000..0xF8FF }

    /**
     * 番茄榜单接口的「书名 / 作者 / 简介」用私用区字符做了字体混淆（PUA），
     * 直接显示会是方框。这里用番茄公开的书籍详情接口 `api/book/info?bookId=` 还原真实文字，
     * 结果落盘缓存（同一本书不重复请求）；接口失败时至少剥离 PUA 字符，避免乱码。
     */
    private suspend fun deobfuscateFanqie(items: List<RankBookItem>): List<RankBookItem> =
        supervisorScope {
            val semaphore = Semaphore(5)
            items.map { item ->
                async(Dispatchers.IO) {
                    val id = item.id.removePrefix("fanqie:")
                    val need = hasPua(item.name) || hasPua(item.author) || hasPua(item.intro)
                    if (!need || id.isBlank()) {
                        item
                    } else {
                        val cached = fanqieCache.getString(id, null)
                        val info = if (!cached.isNullOrBlank()) {
                            cached.split("\u0001").let { p ->
                                Triple(p.getOrNull(0).orEmpty(), p.getOrNull(1).orEmpty(), p.getOrNull(2).orEmpty())
                            }
                        } else {
                            semaphore.withPermit {
                                runCatching {
                                    val body = getText(
                                        "https://fanqienovel.com/api/book/info?bookId=$id",
                                        UA_DESKTOP,
                                        referer = "https://fanqienovel.com/",
                                    )
                                    val dataEl = JsonParser.parseString(body).asJsonObject.get("data")
                                    if (dataEl == null || !dataEl.isJsonObject) return@runCatching null
                                    val data = dataEl.asJsonObject
                                    val n = data.s("bookName")
                                    val a = data.s("authorName").ifBlank { data.s("author") }
                                    val intro = data.s("abstract").ifBlank { data.s("description") }
                                    if (n.isBlank() || hasPua(n)) null else Triple(n, a, intro)
                                }.getOrNull()?.also { (n, a, intro) ->
                                    runCatching {
                                        fanqieCache.edit()
                                            .putString(id, "$n\u0001$a\u0001$intro")
                                            .apply()
                                    }
                                }
                            }
                        }
                        if (info != null) {
                            item.copy(
                                name = info.first,
                                author = info.second,
                                intro = info.third.ifBlank { item.intro.filterNot { c -> c.code in 0xE000..0xF8FF } },
                            )
                        } else {
                            item.copy(
                                name = item.name.filterNot { c -> c.code in 0xE000..0xF8FF }.ifBlank { item.name },
                                author = item.author.filterNot { c -> c.code in 0xE000..0xF8FF },
                                intro = item.intro.filterNot { c -> c.code in 0xE000..0xF8FF },
                            )
                        }
                    }
                }
            }.awaitAll()
        }

    // ---------------- 刺猬猫 ----------------

    /** 新版排行榜单页（/rank-index）里每个榜单的区块标题与指标单位。 */
    private val ciweimaoOverviewCharts = mapOf(
        "no-vip-click" to ("点击榜" to "点击"),
        "yp" to ("月票榜" to "月票"),
        "recommend" to ("推荐榜" to "推荐"),
        "favor" to ("收藏榜" to "收藏"),
        "blade" to ("刀片榜" to "刀片"),
        "buy" to ("订阅榜" to ""),
        "tsukkomi" to ("吐槽榜" to ""),
        "get-update-most-week" to ("更新榜" to "更新"),
        "yp_new" to ("新书榜" to "月票"),
    )

    private val cwBookIdRegex = Regex("/book/(\\d+)")
    private val cwReaderUidRegex = Regex("/reader/(\\d+)")
    private val cwWorksType: java.lang.reflect.Type =
        object : TypeToken<List<RankBookItem>>() {}.type

    /**
     * 刺猬猫榜单（目标 120 位 / 突破 100 位）：
     * 1) 官方分页榜单 /rank-index/{chart}-week/{page}，每页 10 条，翻满 15 页（150 位）——官方可达时直接用；
     * 2) 官方分页被 503 拦掉（部分网络只放行首页 /Rank-index）时，改为「首页全标签 + 同站扩展」重建：
     *    a. 首页 /Rank-index 同一榜单盒内 周/月/总 三个 tab 全部合并（20~30 本，官方排名）；
     *    b. 合并首页全部作品榜，按「上榜次数 × 名次 × 榜权重」计算综合热度，依次补入（≈94 本）；
     *    c. 仍不足 120 时，用上榜作者主页 /reader/{uid} 的同作者其他作品补足。
     *    所有条目都带 resolvedBookUrl=目录页 /chapter-list/{id}，点击可直达内置「刺猬猫（标配）」书源。
     */
    private suspend fun fetchCiweimao(chart: String, category: String = ""): List<RankBookItem> {
        // 选了题材分类：走官方书库分类列表（分类内按可用的官方排序），空结果就是空榜不回落总榜
        if (category.isNotBlank()) return fetchCiweimaoCategory(chart, category).withCiweimaoResolved()
        val paged = fetchCiweimaoPaged(chart)
        if (paged.size >= 100) return paged.withCiweimaoResolved()
        return fetchCiweimaoOverview(chart).withCiweimaoResolved()
    }

    /** 刺猬猫官方书库分类列表里可用的排序参数（与榜单语义最接近的官方排序；无对应的用「综合」）。 */
    private val ciweimaoCategorySorts = mapOf(
        "no-vip-click" to "week_no_vip_click",
        "recommend" to "week_recommend",
        "favor" to "total_favor",
        "get-update-most-week" to "uptime",
    )

    /**
     * 刺猬猫题材分类榜：官方书库分类列表（get-search-book-list，每页 10 条，带真实封面/作者/简介）。
     * 地址形态：/get-search-book-list/{0}-{catId}-{sort}-0-0-0/全部//{page}（需 X-Requested-With）。
     */
    private suspend fun fetchCiweimaoCategory(chart: String, category: String): List<RankBookItem> = coroutineScope {
        val catId = category.trim().toLongOrNull()?.takeIf { it > 0 }
            ?: return@coroutineScope emptyList<RankBookItem>()
        val sort = ciweimaoCategorySorts[chart] ?: "0"
        val path = "0-$catId-$sort-0-0-0"
        val kwAll = java.net.URLEncoder.encode("全部", "UTF-8")
        suspend fun fetchPage(page: Int): String? = withContext(Dispatchers.IO) {
            runCatching {
                getText(
                    "https://www.ciweimao.com/get-search-book-list/$path/$kwAll//$page",
                    UA_DESKTOP,
                    referer = "https://www.ciweimao.com/book_list/",
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest"),
                )
            }.getOrNull()?.takeIf { it.contains("data-book-id") }
        }
        val map = LinkedHashMap<String, RankBookItem>()
        fun parse(html: String?) {
            if (html.isNullOrBlank()) return
            val doc = Jsoup.parse(html)
            doc.select("div.rank-book-list li[data-book-id], li[data-book-id]").forEach liLoop@{ li ->
                val id = li.attr("data-book-id").trim()
                if (id.isBlank() || map.containsKey(id)) return@liLoop
                val title = li.attr("data-book-name").ifBlank {
                    li.selectFirst("p.tit a")?.text().orEmpty()
                }.trim()
                if (title.isBlank()) return@liLoop
                val authorLink = li.selectFirst("p a[href*=/reader/]") ?: li.selectFirst("a[href*=/reader/]")
                val author = authorLink?.text()?.trim().orEmpty()
                val authorUid = authorLink?.attr("href")?.let { href ->
                    cwReaderUidRegex.find(href)?.groupValues?.get(1)
                }.orEmpty()
                val cover = li.selectFirst("a.cover img") ?: li.selectFirst("img")
                val coverUrl = cover?.let { img ->
                    img.attr("data-original").ifBlank { img.attr("src") }
                }.orEmpty().takeUnless { it.contains("transparent.png") }.orEmpty()
                val intro = li.selectFirst("div.desc")?.text()?.trim().orEmpty()
                val yp = li.attr("data-total-yp").toLongOrNull() ?: 0L
                val words = li.attr("data-total-word-count").toLongOrNull() ?: 0L
                map[id] = RankBookItem(
                    id = "ciweimao:$id",
                    platform = RankingPlatform.CIWEIMIAO,
                    name = title,
                    author = author,
                    cover = coverUrl,
                    intro = intro,
                    metricText = if (chart == "yp" && yp > 0) "${formatMetricNumber(yp)} 月票" else "",
                    metricValue = if (chart == "yp") yp else 0L,
                    extra = if (words > 0) formatWordCount(words) else "",
                    authorUid = authorUid,
                )
            }
        }
        parse(fetchPage(1))
        if (map.isEmpty()) return@coroutineScope emptyList<RankBookItem>()
        var page = 2
        while (page <= 10) {
            val batchEnd = minOf(page + 3, 10)
            val htmls = (page..batchEnd).map { p -> async { fetchPage(p) } }.awaitAll()
            val before = map.size
            htmls.forEach { parse(it) }
            if (map.size == before) break
            page = batchEnd + 1
        }
        map.values.take(100).toList()
    }

    private fun List<RankBookItem>.withCiweimaoResolved(): List<RankBookItem> = map { item ->
        val bookId = item.id.removePrefix("ciweimao:")
        if (bookId.isBlank()) return@map item
        val tocUrl = "https://www.ciweimao.com/chapter-list/$bookId"
        item.copy(
            resolvedBookUrl = tocUrl,
            resolvedOrigin = CW_SOURCE_URL,
            resolvedTocUrl = tocUrl,
        )
    }

    private fun ciweimaoRankUrl(base: String, page: Int): String =
        if (page <= 1) "https://www.ciweimao.com/rank-index/$base"
        else "https://www.ciweimao.com/rank-index/$base/$page"

    /** 刺猬猫官方分页榜单页（每页 10 条，UTF-8）。整批失败即停，避免 503 时刷请求。 */
    private suspend fun fetchCiweimaoPaged(chart: String): List<RankBookItem> = coroutineScope {
        val base = if (chart.endsWith("-week")) chart else "$chart-week"
        suspend fun fetchPage(page: Int): String? = withContext(Dispatchers.IO) {
            runCatching {
                getText(
                    ciweimaoRankUrl(base, page),
                    UA_DESKTOP,
                    referer = "https://www.ciweimao.com/rank-index",
                )
            }.getOrNull()?.takeIf { it.contains("rank-book-list") }
        }
        val map = LinkedHashMap<String, RankBookItem>()
        fun parse(html: String?) {
            if (html.isNullOrBlank()) return
            val doc = Jsoup.parse(html)
            val nodes = doc.select("ol.rank-book-list > li[data-book-id]")
            nodes.forEach nodeLoop@{ li ->
                val id = li.attr("data-book-id").trim()
                if (id.isBlank() || map.containsKey(id)) return@nodeLoop
                val title = li.attr("data-book-name").ifBlank {
                    li.selectFirst("h3 a")?.text().orEmpty()
                }.trim()
                if (title.isBlank()) return@nodeLoop
                val authorLink = li.selectFirst("p a[href*=/reader/]")
                val author = authorLink?.text()?.trim().orEmpty()
                val authorUid = authorLink?.attr("href")?.let { href ->
                    cwReaderUidRegex.find(href)?.groupValues?.get(1)
                }.orEmpty()
                val cover = li.selectFirst("a.cover img")?.let { img ->
                    img.attr("data-original").ifBlank { img.attr("src") }
                }.orEmpty().takeUnless { it.contains("transparent.png") }.orEmpty()
                val yp = li.attr("data-total-yp").toLongOrNull() ?: 0L
                val words = li.attr("data-total-word-count").toLongOrNull() ?: 0L
                val intro = li.selectFirst("p.desc")?.text()?.trim().orEmpty()
                map[id] = RankBookItem(
                    id = "ciweimao:$id",
                    platform = RankingPlatform.CIWEIMIAO,
                    name = title,
                    author = author,
                    cover = cover,
                    intro = intro,
                    metricText = if (chart == "yp" && yp > 0) "${formatMetricNumber(yp)} 月票" else "",
                    metricValue = if (chart == "yp") yp else 0L,
                    extra = if (words > 0) formatWordCount(words) else "",
                    authorUid = authorUid,
                )
            }
        }
        parse(fetchPage(1))
        if (map.isEmpty()) return@coroutineScope emptyList()
        var page = 2
        while (page <= CW_PAGED_PAGES) {
            val batchEnd = minOf(page + 4, CW_PAGED_PAGES)
            val htmls = (page..batchEnd).map { p -> async { fetchPage(p) } }.awaitAll()
            val before = map.size
            htmls.forEach { parse(it) }
            if (map.size == before) break
            page = batchEnd + 1
        }
        map.values.take(CW_PAGED_PAGES * 10).toList()
    }

    /**
     * 首页 /Rank-index 兜底重建（官方分页 503 时使用）。
     * 返回：当前榜官方（全部 tab 合并）→ 全站综合热度补位 → 同作者其他作品补位，补到 120 位。
     */
    private suspend fun fetchCiweimaoOverview(chart: String): List<RankBookItem> {
        val spec = ciweimaoOverviewCharts[chart] ?: return emptyList()
        val html = withContext(Dispatchers.IO) {
            listOf(
                "https://www.ciweimao.com/rank-index",
                "https://www.ciweimao.com/Rank-index",
            ).firstNotNullOfOrNull { url ->
                runCatching {
                    getText(url, UA_DESKTOP, referer = "https://www.ciweimao.com/")
                }.getOrNull()?.takeIf { it.contains("J_RecommendBox") }
            }
        } ?: return emptyList()
        val doc = Jsoup.parse(html)
        val boxes = doc.select("div.rank-bd div.J_RecommendBox")
        val weights = authorChartWeights[RankingPlatform.CIWEIMIAO] ?: emptyMap()
        val official = LinkedHashMap<String, RankBookItem>()
        val global = LinkedHashMap<String, Pair<RankBookItem, Double>>()
        boxes.forEach { box ->
            val title = box.selectFirst("h3.title")?.text()?.trim().orEmpty()
            val boxSpec = ciweimaoOverviewCharts.entries.firstOrNull { it.value.first == title }?.value
                ?: return@forEach
            val boxKey = ciweimaoOverviewCharts.entries.first { it.value.first == title }.key
            val boxWeight = weights[boxKey] ?: 1.0
            val unit = boxSpec.second
            val tabs = box.select("ul.tab").ifEmpty { box.select("ul") }
            tabs.forEach tabLoop@{ ul ->
                var rank = 0
                ul.children().filter { it.tagName() == "li" }.forEach liLoop@{ li ->
                    val item = parseCiweimaoOverviewLi(li, unit) ?: return@liLoop
                    rank++
                    val score = boxWeight * (11 - rank).coerceAtLeast(1)
                    val old = global[item.id]
                    if (old == null) {
                        global[item.id] = item to score
                    } else {
                        // 保留信息更全的展示条目，分数累加（多榜多标签上榜更能反映热度）
                        val better = if (item.cover.isNotBlank() && old.first.cover.isBlank()) item else old.first
                        global[item.id] = better to (old.second + score)
                    }
                    if (boxKey == chart && !official.containsKey(item.id)) {
                        official[item.id] = item
                    }
                }
            }
        }
        if (official.isEmpty()) return emptyList()
        val merged = LinkedHashMap<String, RankBookItem>(official)
        // 1) 全站综合热度补位（最多补到 CW_TARGET_COUNT）
        global.entries.sortedByDescending { it.value.second }.forEach { (id, pair) ->
            if (merged.size >= CW_TARGET_COUNT) return@forEach
            if (!merged.containsKey(id)) {
                merged[id] = pair.first.copy(extra = pair.first.extra.ifBlank { "综合热度" })
            }
        }
        // 2) 缺封面/作者的条目补全（目录页取作者 → 作者主页取封面）
        val enriched = enrichCiweimaoOverview(merged.values.toList())
        if (enriched.size >= CW_TARGET_COUNT) return enriched.take(CW_TARGET_COUNT)
        // 3) 同作者其他作品补足到 CW_TARGET_COUNT
        val seen = enriched.mapTo(HashSet()) { it.id }
        val extra = ArrayList<RankBookItem>()
        val uids = LinkedHashSet<String>()
        enriched.forEach { if (it.authorUid.isNotBlank()) uids += it.authorUid }
        for (uid in uids) {
            if (enriched.size + extra.size >= CW_TARGET_COUNT) break
            val authorName = enriched.firstOrNull { it.authorUid == uid }?.author.orEmpty()
            val works = cwAuthorWorks(uid, authorName)
            for (w in works) {
                if (w.id in seen) continue
                seen += w.id
                extra += w
                if (enriched.size + extra.size >= CW_TARGET_COUNT) break
            }
        }
        return enriched + extra
    }

    private fun parseCiweimaoOverviewLi(li: org.jsoup.nodes.Element, unit: String): RankBookItem? {
        val a = li.selectFirst("a[href*=/book/]") ?: return null
        val id = cwBookIdRegex.find(a.attr("href"))?.groupValues?.get(1) ?: return null
        val title = a.attr("title").trim().ifBlank { a.text().trim() }
        if (title.isBlank()) return null
        val cover = li.selectFirst("img")?.let { img ->
            img.attr("data-original").ifBlank { img.attr("src") }
        }.orEmpty().takeUnless { it.contains("transparent.png") }.orEmpty()
        val authorLink = li.selectFirst("p.author a") ?: li.selectFirst("a[href*=/reader/]")
        val author = authorLink?.text()?.trim().orEmpty()
        val authorUid = authorLink?.attr("href")?.let { href ->
            cwReaderUidRegex.find(href)?.groupValues?.get(1)
        }.orEmpty()
        val category = li.selectFirst("b")?.text()?.trim()
            ?.trim('[', ']', '【', '】').orEmpty()
        val num = li.selectFirst("span.num")?.text()?.trim().orEmpty()
        val metricText = if (num.isBlank()) "" else {
            if (unit.isBlank()) num else "$num $unit"
        }
        return RankBookItem(
            id = "ciweimao:$id",
            platform = RankingPlatform.CIWEIMIAO,
            name = title,
            author = author,
            cover = cover,
            category = category,
            metricText = metricText,
            metricValue = if (num.isBlank()) 0L else parseMetric(num),
            authorUid = authorUid,
        )
    }

    /**
     * 新版榜单页只有 NO.1 带封面与作者，其余条目只有书名/分类/指标。
     * 这里给缺封面或缺作者的条目补全：
     *  1) 目录页 /chapter-list/{id} 可拿到作者名与作者 uid（HB.book.up_reader_id 兜底）；
     *  2) 作者主页 /reader/{uid} 的作品列表里有这本书的封面（按 book id 匹配），
     *     同时把该作者的全部作品解析后缓存（用于同作者补位）。
     * 结果缓存到 prefs（封面/作者几乎不变），之后同一本书不再额外请求。
     */
    private suspend fun enrichCiweimaoOverview(items: List<RankBookItem>): List<RankBookItem> {
        val cached = items.map { item ->
            val bookId = item.id.removePrefix("ciweimao:")
            val cacheCover = prefs.getString("cw_cover_$bookId", null).orEmpty()
            val cacheMeta = prefs.getString("cw_meta_$bookId", null).orEmpty()
            val parts = if (cacheMeta.isBlank()) null else cacheMeta.split("\u0001", limit = 2)
            val cover = item.cover.ifBlank { cacheCover }
            val author = item.author.ifBlank { parts?.getOrNull(1).orEmpty() }
            val authorUid = item.authorUid.ifBlank { parts?.getOrNull(0).orEmpty() }
            item.copy(cover = cover, author = author, authorUid = authorUid)
        }
        val needWork = cached.filter { it.cover.isBlank() || it.author.isBlank() || it.authorUid.isBlank() }
        if (needWork.isEmpty()) return cached
        val sem = Semaphore(8)
        val enriched = coroutineScope {
            needWork.map { item ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        withTimeoutOrNull(8000L) { enrichCiweimaoItem(item) } ?: item
                    }
                }
            }.awaitAll()
        }
        val byId = enriched.associateBy { it.id }
        return cached.map { byId[it.id] ?: it }
    }

    private suspend fun enrichCiweimaoItem(item: RankBookItem): RankBookItem {
        val bookId = item.id.removePrefix("ciweimao:")
        if (bookId.isBlank()) return item
        var author = item.author
        var authorUid = item.authorUid
        var cover = item.cover
        if (author.isBlank() || authorUid.isBlank()) {
            val toc = runCatching {
                getText(
                    "https://www.ciweimao.com/chapter-list/$bookId/book_detail",
                    UA_DESKTOP,
                    referer = "https://www.ciweimao.com/",
                )
            }.getOrNull().orEmpty()
            if (toc.isNotBlank()) {
                val doc = Jsoup.parse(toc)
                val link = doc.selectFirst("div.book-catalog div.hd p a[href*=/reader/]")
                if (author.isBlank()) author = link?.text()?.trim().orEmpty()
                if (authorUid.isBlank()) {
                    authorUid = link?.attr("href")?.let { href ->
                        cwReaderUidRegex.find(href)?.groupValues?.get(1)
                    }.orEmpty().ifBlank {
                        Regex("up_reader_id:\\s*(\\d+)").find(toc)?.groupValues?.get(1).orEmpty()
                    }
                }
                if (author.isNotBlank() && authorUid.isNotBlank()) {
                    prefs.edit().putString("cw_meta_$bookId", "$authorUid\u0001$author").apply()
                }
            }
        }
        if (cover.isBlank() && authorUid.isNotBlank()) {
            val readerHtml = runCatching {
                getText(
                    "https://www.ciweimao.com/reader/$authorUid",
                    UA_DESKTOP,
                    referer = "https://www.ciweimao.com/",
                )
            }.getOrNull().orEmpty()
            if (readerHtml.isNotBlank()) {
                val doc = Jsoup.parse(readerHtml)
                val link = doc.select("a[href*=/book/]").firstOrNull { a ->
                    a.attr("href").contains("/book/$bookId") && a.selectFirst("img") != null
                }
                cover = link?.selectFirst("img")?.let { img ->
                    img.attr("data-original").ifBlank { img.attr("src") }
                }.orEmpty().takeUnless { it.contains("transparent.png") }.orEmpty()
                if (cover.isNotBlank()) prefs.edit().putString("cw_cover_$bookId", cover).apply()
                val works = parseCiweimaoReaderWorks(doc, authorUid, author)
                if (works.isNotEmpty()) {
                    prefs.edit()
                        .putString("cw_works_$authorUid", gson.toJson(works))
                        .putLong("cw_works_${authorUid}_at", System.currentTimeMillis())
                        .apply()
                }
            }
        }
        if (author == item.author && authorUid == item.authorUid && cover == item.cover) return item
        return item.copy(author = author, authorUid = authorUid, cover = cover)
    }

    /** 作者主页 /reader/{uid} 的作品列表 → RankBookItem（缓存 24h）。 */
    private suspend fun cwAuthorWorks(uid: String, authorName: String): List<RankBookItem> {
        if (uid.isBlank()) return emptyList()
        val key = "cw_works_$uid"
        val at = prefs.getLong("${key}_at", 0L)
        val cached = prefs.getString(key, null)
        if (!cached.isNullOrBlank() && System.currentTimeMillis() - at < CW_WORKS_TTL_MS) {
            val list = runCatching { gson.fromJson<List<RankBookItem>>(cached, cwWorksType) }.getOrNull()
            if (!list.isNullOrEmpty()) {
                return list.map { w -> if (w.author.isBlank() && authorName.isNotBlank()) w.copy(author = authorName) else w }
            }
        }
        val readerHtml = withContext(Dispatchers.IO) {
            runCatching {
                getText("https://www.ciweimao.com/reader/$uid", UA_DESKTOP, referer = "https://www.ciweimao.com/")
            }.getOrNull().orEmpty()
        }
        if (readerHtml.isBlank()) return emptyList()
        val works = parseCiweimaoReaderWorks(Jsoup.parse(readerHtml), uid, authorName)
        if (works.isNotEmpty()) {
            prefs.edit()
                .putString(key, gson.toJson(works))
                .putLong("${key}_at", System.currentTimeMillis())
                .apply()
        }
        return works
    }

    private fun parseCiweimaoReaderWorks(
        doc: org.jsoup.nodes.Document,
        uid: String,
        authorName: String,
    ): List<RankBookItem> {
        val out = ArrayList<RankBookItem>()
        doc.select("div.homepage-box-works li").forEach liLoop@{ li ->
            val a = li.selectFirst("a[href*=/book/]") ?: return@liLoop
            val id = cwBookIdRegex.find(a.attr("href"))?.groupValues?.get(1) ?: return@liLoop
            if (out.any { it.id == "ciweimao:$id" }) return@liLoop
            val name = a.attr("title").trim()
                .ifBlank { li.selectFirst("h3.title a")?.text()?.trim().orEmpty() }
                .ifBlank { a.text().trim() }
            if (name.isBlank()) return@liLoop
            val cover = li.selectFirst("img")?.let { img ->
                img.attr("data-original").ifBlank { img.attr("src") }
            }.orEmpty().takeUnless { it.contains("transparent.png") }.orEmpty()
            val spans = li.select("p.intro span").map { it.text().trim() }
            val words = spans.getOrNull(0).orEmpty()
            val category = spans.getOrNull(1).orEmpty()
            out += RankBookItem(
                id = "ciweimao:$id",
                platform = RankingPlatform.CIWEIMIAO,
                name = name,
                author = authorName,
                cover = cover,
                category = category,
                metricText = if (words.isNotBlank()) "${words}字" else "",
                extra = "同作者",
                authorUid = uid,
            )
        }
        return out
    }

    // ---------------- 飞卢 ----------------

    /**
     * 飞卢官方完整榜单页（/Rank_1.html 只是 5 个 6 条小榜的聚合页，不是完整榜）：
     * 完整榜地址形如 /y_0_0_0_0_3_15_1.html，每页 30 条，取前 4 页 = 官方前 100 位。
     */
    private suspend fun fetchFeilu(chart: String, category: String = ""): List<RankBookItem> = coroutineScope {
        val rawBase = feiluChartBases[chart] ?: error("未知飞卢榜单：$chart")
        // 题材分类：榜单地址第二段是官方分类 id（如 y_1_0_0_0_0_4 = 玄幻奇幻 + 周鲜花），空为全站
        val catId = category.trim().toLongOrNull()?.takeIf { it > 0 }
        val base = if (catId != null) rawBase.replaceFirst("y_0_", "y_${catId}_") else rawBase
        suspend fun fetchPage(page: Int): String? = withContext(Dispatchers.IO) {
            runCatching {
                getText(
                    "https://b.faloo.com/${base}_$page.html",
                    UA_DESKTOP,
                    referer = "https://b.faloo.com/",
                    charset = Charset.forName("GBK"),
                )
            }.getOrNull()
        }
        // 先串行拉第 1 页（首次可能触发 C3VK 挑战，getText 内自动带 cookie 重试），再并发拉 2~4 页
        val first = fetchPage(1)
        val pages = listOf(first) + (2..4).map { page -> async { fetchPage(page) } }.awaitAll()
        val map = LinkedHashMap<String, RankBookItem>()
        pages.forEach pageLoop@{ html ->
            if (html.isNullOrBlank()) return@pageLoop
            val doc = Jsoup.parse(html)
            doc.select("div.TwoBox02_02").forEach itemLoop@{ item ->
                val a = item.selectFirst("h1 a") ?: item.selectFirst("a[href*=.html]") ?: return@itemLoop
                val href = a.absUrl("href").ifBlank { a.attr("href") }
                val id = Regex("/(\\d+)\\.html").find(href)?.groupValues?.get(1) ?: return@itemLoop
                val title = a.attr("title").ifBlank { a.text() }.trim()
                if (title.isBlank() || map.containsKey(id)) return@itemLoop
                val author = item.selectFirst(".TwoBox02_09 a")?.text()?.trim().orEmpty()
                // 第 2 个 TwoBox02_05 是信息条：「分类|月票：870|字数：123万|日期：25日新」
                val metaBox = item.select(".TwoBox02_05").getOrNull(1)
                val metaParts = metaBox?.text().orEmpty()
                    .split("|").map { it.trim() }.filter { it.isNotBlank() }
                val category = metaParts.firstOrNull { !it.contains("：") }.orEmpty()
                val intro = item.selectFirst(".TwoBox02_06 a")?.text()?.trim().orEmpty()
                val cover = item.selectFirst(".TwoBox02_03 img")?.let { img ->
                    img.attr("data-original").ifBlank { img.attr("src") }
                }.orEmpty().let { if (it.startsWith("//")) "https:$it" else it }
                val metric = metaParts.firstOrNull { s ->
                    s.contains("：") && !s.startsWith("字数") && !s.startsWith("日期")
                }.orEmpty()
                map[id] = RankBookItem(
                    id = "feilu:$id",
                    platform = RankingPlatform.FEILU,
                    name = title,
                    author = author,
                    cover = cover,
                    intro = intro,
                    category = category,
                    metricText = metric.ifBlank { "" },
                    metricValue = parseMetric(metric.substringAfter("：", "")),
                )
            }
        }
        if (map.isEmpty()) error("飞卢榜单暂时无法获取，请稍后重试")
        map.values.take(100).toList()
    }

    // ---------------- 作家榜（刺猬猫/飞卢聚合榜 + 作者头像） ----------------

    private val authorAggPrefs = appContext.getSharedPreferences("ranking_author_agg_v1", Context.MODE_PRIVATE)
    private val ciweimaoAvatarPrefs = appContext.getSharedPreferences("ciweimao_author_avatar_v1", Context.MODE_PRIVATE)
    private val authorAggTtlMs = 3 * 60 * 60 * 1000L
    private val authorAvatarTtlMs = 30L * 24 * 3600 * 1000L

    /** 各榜权重：月票/推荐类 1.5，刀片/打赏/新书PK/催更/吐槽 1.2，点击/收藏/订阅/鲜花 1.0，更新/新书 0.8。 */
    private val authorChartWeights: Map<RankingPlatform, Map<String, Double>> = mapOf(
        RankingPlatform.CIWEIMIAO to mapOf(
            "yp" to 1.5, "recommend" to 1.5, "blade" to 1.2, "tsukkomi" to 1.2,
            "no-vip-click" to 1.0, "favor" to 1.0, "buy" to 1.0,
            "get-update-most-week" to 0.8, "yp_new" to 0.8,
        ),
        RankingPlatform.FEILU to mapOf(
            "yuepiao" to 1.5, "dashang" to 1.2, "xinshu_pk" to 1.2, "cuigeng" to 1.2,
            "click" to 1.0, "favor" to 1.0, "flower" to 1.0, "update" to 0.8,
        ),
    )

    private data class AggWork(
        val rank: Int,
        val chartTitle: String,
        val metric: String,
        val cover: String = "",
        val bookUrl: String = "",
        val origin: String = "",
        val tocUrl: String = "",
    )

    private data class AuthorAggregate(
        val name: String,
        var score: Double = 0.0,
        var bestRank: Int = Int.MAX_VALUE,
        var bestChart: String = "",
        val chartTitles: LinkedHashSet<String> = linkedSetOf(),
        /** 书名 -> 最好名次 / 来源榜 / 该榜指标 + 真实封面与书源信息 */
        val works: LinkedHashMap<String, AggWork> = linkedMapOf(),
        var uid: String = "",
    )

    /**
     * 刺猬猫 / 飞卢的聚合作家榜（非官方排名）：
     * 拉取该平台全部官方作品榜（复用 10 分钟榜单缓存），按作者聚合上榜作品数、最好名次与加权得分，
     * 产出前 80 位热度作家。刺猬猫作者头像从作者主页抓取并落盘缓存 30 天；飞卢使用首字渐变圆。
     */
    suspend fun aggregatedAuthorBoard(platform: RankingPlatform): RankingAuthorBoard? {
        if (platform != RankingPlatform.CIWEIMIAO && platform != RankingPlatform.FEILU) return null
        val cacheKey = "agg_v4|${platform.name}"
        val cachedRaw = authorAggPrefs.getString(cacheKey, null)
        val cachedAt = authorAggPrefs.getLong("${cacheKey}_at", 0L)
        val cached = cachedRaw?.let {
            runCatching { gson.fromJson(it, RankingAuthorBoard::class.java) }.getOrNull()
        }
        if (cached != null && System.currentTimeMillis() - cachedAt < authorAggTtlMs) {
            return cached
        }
        val specs = charts(platform)
        val weights = authorChartWeights[platform] ?: emptyMap()
        val chartItems: List<Pair<RankChartSpec, List<RankBookItem>>> = coroutineScope {
            val semaphore = Semaphore(3)
            specs.map { spec ->
                async(Dispatchers.IO) {
                    val items = runCatching {
                        semaphore.withPermit { fetch(platform, spec.key, "", "male", force = false).items }
                    }.getOrDefault(emptyList())
                    spec to items
                }
            }.awaitAll()
        }
        val map = LinkedHashMap<String, AuthorAggregate>()
        chartItems.forEach { (spec, items) ->
            val weight = weights[spec.key] ?: 1.0
            items.forEachIndexed { index, book ->
                val author = book.author.trim()
                if (author.isEmpty()) return@forEachIndexed
                val rank = (index + 1).coerceIn(1, 100)
                val agg = map.getOrPut(author) { AuthorAggregate(author) }
                agg.score += weight * (101 - rank)
                agg.chartTitles.add(spec.title)
                if (rank < agg.bestRank) {
                    agg.bestRank = rank
                    agg.bestChart = spec.title
                }
                val prev = agg.works[book.name]
                if (prev == null || prev.rank > rank) {
                    agg.works[book.name] = AggWork(
                        rank = rank,
                        chartTitle = spec.title,
                        metric = book.metricText,
                        cover = book.cover,
                        bookUrl = book.resolvedBookUrl.orEmpty(),
                        origin = book.resolvedOrigin.orEmpty(),
                        tocUrl = book.resolvedTocUrl.orEmpty(),
                    )
                }
                if (agg.uid.isBlank() && book.authorUid.isNotBlank()) agg.uid = book.authorUid
            }
        }
        if (map.isEmpty()) return cached
        val ranked = map.values.sortedByDescending { it.score }.take(80)
        val avatarMap: Map<String, String> = if (platform == RankingPlatform.CIWEIMIAO) {
            fetchCiweimaoAuthorsAvatars(ranked.mapNotNull { it.uid.takeIf { u -> u.isNotBlank() } })
        } else {
            emptyMap()
        }
        val authors = ranked.map { agg ->
            val topWorks = agg.works.entries.sortedBy { it.value.rank }.take(8)
            val bio = buildString {
                append("据${platform.label}官方全部作品榜自动聚合（非官方排名）：")
                append("上榜 ${agg.chartTitles.size} 个榜（${agg.chartTitles.joinToString("、")}），")
                append("共 ${agg.works.size} 部作品上榜，最好成绩第 ${agg.bestRank} 名（${agg.bestChart}）。")
                val topWork = topWorks.firstOrNull()
                if (topWork != null) {
                    append("代表上榜作《${topWork.key}》")
                    val metric = topWork.value.metric
                    if (metric.isNotBlank()) append("（$metric）")
                    append("。")
                }
            }
            RankingAuthor(
                name = agg.name,
                badge = if (platform == RankingPlatform.CIWEIMIAO) "刺猬猫 · 聚合热度" else "飞卢 · 聚合热度",
                bio = bio,
                works = topWorks.map { it.key },
                title = "上榜 ${agg.chartTitles.size} 榜 · ${agg.works.size} 部作品 · 最高第 ${agg.bestRank} 名",
                avatar = avatarMap[agg.uid].orEmpty(),
                workItems = topWorks.map { (name, w) ->
                    RankingAuthorWork(
                        name = name,
                        cover = w.cover,
                        bookUrl = w.bookUrl,
                        origin = w.origin,
                        tocUrl = w.tocUrl,
                    )
                },
            )
        }
        val board = RankingAuthorBoard(
            key = if (platform == RankingPlatform.CIWEIMIAO) "ciweimao_agg" else "feilu_agg",
            title = if (platform == RankingPlatform.CIWEIMIAO) "刺猬猫热度作家榜" else "飞卢热度作家榜",
            subtitle = "据官方全部作品榜实时聚合 · 非官方排名",
            authors = authors,
            description = "把${platform.label}官方全部作品榜（共 ${specs.size} 个榜、每榜前 100 位）按作者聚合：月票/推荐类权重更高，综合上榜作品数、最好名次与加权得分排序，产出 ${authors.size} 位热度作家。本站聚合、非官方榜单，仅供找书参考；点开看作者上榜作品。",
            accent = if (platform == RankingPlatform.CIWEIMIAO) 0xFFC0267C else 0xFF3A2A1E,
            accentEnd = if (platform == RankingPlatform.CIWEIMIAO) 0xFFF08BB8 else 0xFFD9A24A,
            badgeLabel = "本站聚合 · 非官方",
            footer = "据${platform.label}官方公开作品榜自动聚合（实时更新，非官方排名）",
        )
        authorAggPrefs.edit()
            .putString(cacheKey, gson.toJson(board))
            .putLong("${cacheKey}_at", System.currentTimeMillis())
            .apply()
        return board
    }

    /** 刺猬猫作者头像：抓作者主页 img#userAvatar 的 data-original，落盘缓存 30 天。 */
    private suspend fun fetchCiweimaoAuthorsAvatars(uids: List<String>): Map<String, String> = coroutineScope {
        val semaphore = Semaphore(6)
        val now = System.currentTimeMillis()
        uids.distinct().take(40).map { uid ->
            async(Dispatchers.IO) {
                val cached = ciweimaoAvatarPrefs.getString(uid, null)
                val cachedAt = ciweimaoAvatarPrefs.getLong("${uid}_at", 0L)
                if (cached != null && now - cachedAt < authorAvatarTtlMs) {
                    return@async uid to cached
                }
                val url = runCatching {
                    semaphore.withPermit {
                        val html = getText(
                            "https://www.ciweimao.com/reader/$uid",
                            UA_DESKTOP,
                            referer = "https://www.ciweimao.com/",
                        )
                        val img = Jsoup.parse(html).selectFirst("img#userAvatar")
                        val src = img?.attr("data-original").orEmpty()
                            .ifBlank { img?.attr("src").orEmpty() }
                        if (src.contains("avatar-default") || src.contains("transparent")) "" else src
                    }
                }.getOrDefault("")
                if (url.isNotBlank()) {
                    ciweimaoAvatarPrefs.edit().putString(uid, url).putLong("${uid}_at", now).apply()
                }
                uid to url
            }
        }.awaitAll().toMap()
    }

    // ---------------- 作者作品解析（真实封面 + 直达书籍详情） ----------------

    private val authorWorkPrefs = appContext.getSharedPreferences("author_work_v1", Context.MODE_PRIVATE)

    private fun authorWorkCacheKey(work: String, author: String, platform: RankingPlatform?): String =
        "aw2|${platform?.name.orEmpty()}|${normalizeTitle(work)}|${normalizeTitle(author)}"

    /**
     * 按书名 + 作者 + 平台把一部作品解析成带真实封面与书源定位的条目（缓存 7 天）。
     * 解析成功后返回的条目带 resolvedBookUrl / resolvedOrigin，可直接进入书籍详情；
     * 失败返回 null（调用方回退到按书名搜索流程）。
     */
    suspend fun resolveAuthorWork(
        workName: String,
        author: String,
        platform: RankingPlatform?,
    ): RankBookItem? = withContext(Dispatchers.IO) {
        if (workName.isBlank()) return@withContext null
        val key = authorWorkCacheKey(workName, author, platform)
        val at = authorWorkPrefs.getLong("${key}_at", 0L)
        val saved = authorWorkPrefs.getString(key, null)
        if (!saved.isNullOrBlank() && System.currentTimeMillis() - at < RESOLVE_CACHE_TTL_MS) {
            runCatching { gson.fromJson(saved, RankBookItem::class.java) }.getOrNull()?.let {
                if (it.resolvedBookUrl != null || it.cover.isNotBlank()) return@withContext it
            }
        }
        val resolved = runCatching { resolveAuthorWorkRemote(workName, author, platform) }.getOrNull()
        if (resolved != null) {
            authorWorkPrefs.edit()
                .putString(key, gson.toJson(resolved))
                .putLong("${key}_at", System.currentTimeMillis())
                .remove(authorHintKey(workName, author, platform))
                .apply()
        }
        resolved
    }

    // ---------------- 作者作品在线搜索（作者不在任何榜单/档案时的兜底） ----------------

    /**
     * 按作者名在线搜作品：书籍详情页点作者进入的作者页，作者多半不在榜单档案里（普通作者或笔名写法略有出入），
     * 这里按平台在线搜索并只保留作者名匹配的条目；结果带 resolvedBookUrl / resolvedOrigin，
     * 点作品卡直接进入书籍详情（不再跳到搜索页）。
     */
    suspend fun searchAuthorWorks(author: String, platform: RankingPlatform?): List<RankBookItem> =
        withContext(Dispatchers.IO) {
            val key = author.trim()
            if (key.isEmpty()) return@withContext emptyList()
            val cacheKey = "sa2|${platform?.name.orEmpty()}|${normalizeTitle(key)}"
            val at = authorWorkPrefs.getLong("${cacheKey}_at", 0L)
            val saved = authorWorkPrefs.getString(cacheKey, null)
            if (!saved.isNullOrBlank() && System.currentTimeMillis() - at < RESOLVE_CACHE_TTL_MS) {
                val cached = runCatching {
                    gson.fromJson(saved, Array<RankBookItem>::class.java)?.toList()
                }.getOrNull()
                if (cached != null) return@withContext cached
            }
            val result = when (platform) {
                RankingPlatform.QIDIAN -> runCatching { searchQidianAuthor(key) }.getOrDefault(emptyList())
                RankingPlatform.FANQIE -> runCatching { searchFanqieAuthor(key) }.getOrDefault(emptyList())
                RankingPlatform.CIWEIMIAO -> runCatching { searchCiweimaoAuthor(key) }.getOrDefault(emptyList())
                RankingPlatform.FEILU -> runCatching { searchFeiluAuthor(key) }.getOrDefault(emptyList())
                null -> {
                    // 作者不属于任何榜单档案（只知道作者名，不知道平台）：按 起点→番茄→刺猬猫→飞卢 顺序命中即止，
                    // 不再四路并发合并——否则起点作者会混进番茄的同名作者作品（同名书误匹配）。
                    var res = runCatching { searchQidianAuthor(key) }.getOrDefault(emptyList())
                    if (res.isEmpty()) res = runCatching { searchFanqieAuthor(key) }.getOrDefault(emptyList())
                    if (res.isEmpty()) res = runCatching { searchCiweimaoAuthor(key) }.getOrDefault(emptyList())
                    if (res.isEmpty()) res = runCatching { searchFeiluAuthor(key) }.getOrDefault(emptyList())
                    res
                }
            }.map { item ->
                if (item.author.trim().isNotEmpty() && item.author.trim() != key) item.copy(authorMismatch = true) else item
            }.distinctBy { normalizeTitle(it.name) }.take(18)
            if (result.isNotEmpty()) {
                authorWorkPrefs.edit()
                    .putString(cacheKey, gson.toJson(result))
                    .putLong("${cacheKey}_at", System.currentTimeMillis())
                    .apply()
            }
            result
        }

    /** 搜索结果的作者名是否匹配：精确 / 去空格精确 / 长度 ≥3 的前后缀包含（如「云巅之游」↔「云巅之游鱼」）。 */
    private fun authorNameMatches(candidate: String, query: String): Boolean {
        val c = candidate.trim()
        val q = query.trim()
        if (c.isEmpty() || q.isEmpty()) return false
        if (c == q || c.replace(" ", "") == q.replace(" ", "")) return true
        if (q.length >= 3 && (c.contains(q, ignoreCase = true) || q.contains(c, ignoreCase = true))) return true
        return false
    }

    private fun searchFanqieAuthor(author: String): List<RankBookItem> {
        val url = "https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/?aid=1967&offset=0&q=" +
            java.net.URLEncoder.encode(author, "UTF-8")
        val body = getText(url, UA_MOBILE, referer = "https://fanqienovel.com/")
        val arr = JsonParser.parseString(body).asJsonObject["data"]?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("ret_data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<RankBookItem>()
        var seedBookId = ""
        arr.forEach { el ->
            val o = runCatching { el.asJsonObject }.getOrNull() ?: return@forEach
            val id = o.s("book_id").ifBlank { o.s("bookId") }
            if (id.isBlank()) return@forEach
            val name = o.s("title").trim()
            val au = o.s("author").trim()
            if (name.isBlank()) return@forEach
            val genre = o.s("genre")
            if (genre.isNotBlank() && genre != "0") return@forEach
            if (!authorNameMatches(au, author)) return@forEach
            if (seedBookId.isEmpty()) seedBookId = id
            out.add(
                RankBookItem(
                    id = "fanqie:$id",
                    platform = RankingPlatform.FANQIE,
                    name = name,
                    author = au,
                    cover = normalizeFanqieCover(o.s("thumb_url")),
                    intro = o.s("abstract"),
                    category = o.s("category"),
                    resolvedBookUrl = "https://fanqienovel.com/api/book/info?bookId=$id",
                    resolvedOrigin = FANQIE_SOURCE_URL,
                )
            )
        }
        // 用搜到的第一本 → book/info 取 authorId → 作者主页（author-page/{id}）列出全部作品，再逐本 info 取干净书名/封面
        if (seedBookId.isNotBlank()) {
            val full = runCatching { fanqieAuthorAllWorks(seedBookId, author) }.getOrDefault(emptyList())
            if (full.isNotEmpty()) return full
        }
        return out.distinctBy { it.id }
    }

    /** 番茄作者主页全部作品：author-page HTML 只取 book id（页面文字有字体混淆），书名/封面用 book/info 接口取干净值。 */
    private fun fanqieAuthorAllWorks(seedBookId: String, author: String): List<RankBookItem> {
        val seed = fanqieBookInfo(seedBookId) ?: return emptyList()
        val authorId = seed.s("authorId").ifBlank { seed.s("creatorId") }
        if (authorId.isBlank()) return emptyList()
        val html = runCatching {
            getText("https://fanqienovel.com/author-page/$authorId", UA_MOBILE, referer = "https://fanqienovel.com/")
        }.getOrNull().orEmpty()
        if (html.isBlank()) return emptyList()
        // 作者页有两种版式：旧版 div.book-item > h2.title > a[href=/page/id]，新版 a.book-item[href=/page/id]，
        // 两者都含 /page/{bookId} 链接，直接按链接提取 id（页面文字有字体混淆，书名一律走 book/info 取干净值）。
        val ids = LinkedHashSet<String>()
        Regex("/page/(\\d+)").findAll(html).forEach { m ->
            val id = m.groupValues[1]
            if (id.isNotBlank()) ids.add(id)
        }
        if (ids.isEmpty()) return emptyList()
        val out = ArrayList<RankBookItem>()
        ids.take(20).forEach { id ->
            val info = runCatching { fanqieBookInfo(id) }.getOrNull() ?: return@forEach
            val name = info.s("bookName").trim()
            val au = info.s("authorName").trim()
            if (name.isBlank()) return@forEach
            if (au.isNotBlank() && !authorNameMatches(au, author)) return@forEach
            out.add(
                RankBookItem(
                    id = "fanqie:$id",
                    platform = RankingPlatform.FANQIE,
                    name = name,
                    author = au.ifBlank { author.trim() },
                    cover = normalizeFanqieCover(info.s("thumbUri")),
                    intro = info.s("abstract"),
                    category = fanqieCategoryName(info.s("categoryV2")),
                    resolvedBookUrl = "https://fanqienovel.com/api/book/info?bookId=$id",
                    resolvedOrigin = FANQIE_SOURCE_URL,
                    authorMismatch = au.isNotBlank() && au.trim() != author.trim(),
                )
            )
        }
        return out.distinctBy { it.id }
    }

    private fun fanqieBookInfo(bookId: String): com.google.gson.JsonObject? {
        val body = runCatching {
            getText("https://fanqienovel.com/api/book/info?bookId=$bookId", UA_MOBILE, referer = "https://fanqienovel.com/")
        }.getOrNull().orEmpty()
        if (body.isBlank()) return null
        return runCatching {
            JsonParser.parseString(body).asJsonObject["data"]?.takeIf { it.isJsonObject }?.asJsonObject
        }.getOrNull()
    }

    private fun fanqieCategoryName(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching {
            val arr = JsonParser.parseString(raw).asJsonArray
            arr.firstOrNull()?.asJsonObject?.get("Name")?.asString.orEmpty()
        }.getOrDefault("")
    }

    private fun searchCiweimaoAuthor(author: String): List<RankBookItem> {
        val kw = java.net.URLEncoder.encode(author, "UTF-8")
        val out = ArrayList<RankBookItem>()
        for (page in 1..2) {
            val url = "https://www.ciweimao.com/get-search-book-list/0-0-1-0-0-0/$kw//$page"
            val html = runCatching {
                getText(
                    url, UA_DESKTOP,
                    referer = "https://www.ciweimao.com/",
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest"),
                )
            }.getOrNull().orEmpty()
            if (html.isBlank()) break
            val doc = Jsoup.parse(html)
            var matchedCount = 0
            doc.select("div.rank-book-list li[data-book-id], li[data-book-id]").forEach liLoop@{ li ->
                val id = li.attr("data-book-id").trim()
                if (id.isBlank()) return@liLoop
                val name = li.attr("data-book-name").ifBlank { li.selectFirst("p.tit a")?.text().orEmpty() }.trim()
                if (name.isBlank()) return@liLoop
                val authorLink = li.selectFirst("p a[href*=/reader/]") ?: li.selectFirst("a[href*=/reader/]")
                val au = authorLink?.text()?.trim().orEmpty()
                if (!authorNameMatches(au, author)) return@liLoop
                val cover = li.selectFirst("a.cover img")?.let { img ->
                    img.attr("data-original").ifBlank { img.attr("src") }
                }.orEmpty().takeUnless { it.contains("transparent.png") }.orEmpty()
                val toc = "https://www.ciweimao.com/chapter-list/$id"
                out.add(
                    RankBookItem(
                        id = "ciweimao:$id",
                        platform = RankingPlatform.CIWEIMIAO,
                        name = name,
                        author = au,
                        cover = cover,
                        intro = li.selectFirst("div.desc")?.text()?.trim().orEmpty(),
                        resolvedBookUrl = toc,
                        resolvedOrigin = CW_SOURCE_URL,
                        resolvedTocUrl = toc,
                    )
                )
                matchedCount++
            }
            if (matchedCount == 0) break
        }
        return out.distinctBy { it.id }
    }

    private fun searchQidianAuthor(author: String): List<RankBookItem> {
        val kw = java.net.URLEncoder.encode(author, "UTF-8")
        val html = runCatching {
            getText("https://m.qidian.com/so/$kw.html?pageNum=1", UA_MOBILE, referer = "https://m.qidian.com/")
        }.getOrNull().orEmpty()
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html)
        // 1) 搜索页「作者区」→ 作者主页（作者名下全部作品，含已完结老书）
        val authorHref = doc.select("a[href*=/author/]").firstOrNull { a ->
            val href = a.attr("href")
            Regex("/author/(\\d+)").containsMatchIn(href) &&
                (a.text().trim().startsWith(author.trim()) || a.selectFirst("h3, h2, p, span")?.text()?.trim() == author.trim())
        }?.attr("href").orEmpty()
        val authorId = Regex("/author/(\\d+)").find(authorHref)?.groupValues?.get(1)
        if (authorId != null) {
            val page = runCatching {
                getText("https://m.qidian.com/author/$authorId/", UA_MOBILE, referer = "https://m.qidian.com/")
            }.getOrNull().orEmpty()
            val all = parseQidianAuthorPage(page, author)
            if (all.isNotEmpty()) return all
        }
        // 2) 回退：搜索页里的作品条目
        val out = ArrayList<RankBookItem>()
        doc.select("a[data-bid]").forEach { a ->
            val bid = a.attr("data-bid").trim()
            if (bid.isBlank()) return@forEach
            val name = a.selectFirst("h2")?.text()?.trim().orEmpty()
            val au = a.selectFirst("p[class^=_searchBookAuthor]")?.text()?.trim().orEmpty()
            if (name.isBlank() || !authorNameMatches(au, author)) return@forEach
            val cover = a.selectFirst("img")?.let { img ->
                img.attr("data-src").ifBlank { img.attr("src") }
            }.orEmpty().let { if (it.startsWith("//")) "https:$it" else it }
            out.add(
                RankBookItem(
                    id = "qidian:$bid",
                    platform = RankingPlatform.QIDIAN,
                    name = name,
                    author = au,
                    cover = cover,
                    intro = a.selectFirst("p[class^=_searchBookDesc]")?.text()?.trim().orEmpty(),
                    resolvedBookUrl = "https://m.qidian.com/book/$bid/",
                    resolvedOrigin = QIDIAN_SOURCE_URL,
                )
            )
        }
        return out.distinctBy { it.id }
    }

    /** 起点作者主页（m.qidian.com/author/{id}/）内嵌 pageProps.pageData.allBook → 全部作品。 */
    private fun parseQidianAuthorPage(html: String, author: String): List<RankBookItem> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html)
        val out = ArrayList<RankBookItem>()
        doc.select("script").forEach scriptLoop@{ sc ->
            if (out.isNotEmpty()) return@scriptLoop
            val text = sc.data().takeIf { it.length > 200 } ?: sc.html()
            if (!text.contains("\"allBook\"")) return@scriptLoop
            val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return@scriptLoop
            val pageData = root.get("pageContext")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("pageProps")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("pageData")?.takeIf { it.isJsonObject }?.asJsonObject ?: return@scriptLoop
            val arr = pageData.get("allBook")?.takeIf { it.isJsonArray }?.asJsonArray ?: return@scriptLoop
            arr.forEach { el ->
                val o = runCatching { el.asJsonObject }.getOrNull() ?: return@forEach
                val bid = o.s("bid").trim()
                val name = o.s("bName").trim()
                if (bid.isBlank() || name.isBlank()) return@forEach
                out.add(
                    RankBookItem(
                        id = "qidian:$bid",
                        platform = RankingPlatform.QIDIAN,
                        name = name,
                        author = author.trim(),
                        cover = "https://bookcover.yuewen.com/qdbimg/349573/$bid/180",
                        intro = o.s("desc"),
                        category = listOf(o.s("chanName"), o.s("subCateName"))
                            .filter { it.isNotBlank() }.distinct().joinToString("·"),
                        resolvedBookUrl = "https://m.qidian.com/book/$bid/",
                        resolvedOrigin = QIDIAN_SOURCE_URL,
                    )
                )
            }
        }
        return out.distinctBy { it.id }
    }

    private suspend fun searchFeiluAuthor(author: String): List<RankBookItem> {
        val parts = runCatching { bookSourceRepository.getAllTextEnabledPart() }.getOrDefault(emptyList())
        val sources = parts.mapNotNull { part -> runCatching { part.getBookSource() }.getOrNull() }
        val matched = sources.filter { src ->
            val hay = src.bookSourceName + " " + src.bookSourceUrl + " " + src.searchUrl.orEmpty()
            hay.contains("飞卢", ignoreCase = true) || hay.contains("faloo", ignoreCase = true)
        }.sortedByDescending { it.weight }.take(2)
        val out = ArrayList<RankBookItem>()
        for (src in matched) {
            val books = runCatching {
                withTimeoutOrNull(SOURCE_TIMEOUT_MS) { WebBook.searchBookAwait(src, author) }
            }.getOrNull().orEmpty()
            books.filter { authorNameMatches(it.author, author) }.forEach { sb ->
                out.add(
                    RankBookItem(
                        id = "src:${sb.bookUrl}",
                        platform = RankingPlatform.FEILU,
                        name = sb.name,
                        author = sb.author.ifBlank { author },
                        cover = sb.coverUrl.orEmpty(),
                        intro = sb.intro.orEmpty(),
                        category = sb.kind.orEmpty(),
                        resolvedBookUrl = sb.bookUrl,
                        resolvedOrigin = sb.origin,
                        resolvedTocUrl = sb.tocUrl.takeIf { it.isNotBlank() },
                    )
                )
            }
            if (out.isNotEmpty()) break
        }
        return out.distinctBy { it.id }
    }

    private suspend fun resolveAuthorWorkRemote(
        workName: String,
        author: String,
        platform: RankingPlatform?,
    ): RankBookItem? = when (platform) {
        RankingPlatform.QIDIAN -> searchQidianBook(workName, author)
        RankingPlatform.FANQIE -> searchFanqieBook(workName, author)
        RankingPlatform.CIWEIMIAO -> searchCiweimaoBook(workName, author)
        RankingPlatform.FEILU -> searchBuiltInSourceBook(workName, author, RankingPlatform.FEILU, listOf("飞卢", "faloo"))
        null -> searchBuiltInSourceBook(workName, author, null, emptyList())
    }

    /** 起点移动端搜索页：解析真实封面（bookcover.yuewen.com）与 bid，直达 https://m.qidian.com/book/{bid}/ */
    private fun searchQidianBook(workName: String, author: String): RankBookItem? {
        val url = "https://m.qidian.com/so/${java.net.URLEncoder.encode(workName, "UTF-8")}.html?pageNum=1"
        val html = getText(url, UA_MOBILE, referer = "https://m.qidian.com/")
        val doc = Jsoup.parse(html)
        var best: RankBookItem? = null
        var bestScore = 0
        var mismatchHint: Pair<String, String>? = null
        doc.select("a[data-bid]").forEach { a ->
            val bid = a.attr("data-bid").trim()
            if (bid.isBlank()) return@forEach
            val name = a.selectFirst("h2")?.text()?.trim().orEmpty()
            val au = a.selectFirst("p[class^=_searchBookAuthor]")?.text()?.trim().orEmpty()
            if (author.isNotBlank() && au.isNotBlank() && !sameAuthorName(au, author) && titleSimilar(name, workName)) {
                if (mismatchHint == null) mismatchHint = name to au
                return@forEach
            }
            val score = scoreMatch(name, au, workName, author, 0)
            if (score < MIN_MATCH_SCORE || score <= bestScore) return@forEach
            val cover = a.selectFirst("img")?.let { img ->
                img.attr("data-src").ifBlank { img.attr("src") }
            }.orEmpty().let { if (it.startsWith("//")) "https:$it" else it }
            val desc = a.selectFirst("p[class^=_searchBookDesc]")?.text()?.trim().orEmpty()
            bestScore = score
            best = RankBookItem(
                id = "qidian:$bid",
                platform = RankingPlatform.QIDIAN,
                name = name.ifBlank { workName },
                author = au.ifBlank { author },
                cover = cover,
                intro = desc,
                resolvedBookUrl = "https://m.qidian.com/book/$bid/",
                resolvedOrigin = QIDIAN_SOURCE_URL,
                authorMismatch = au.isNotBlank() && au.trim() != author.trim(),
            )
        }
        if (best == null) mismatchHint?.let { recordAuthorHint(workName, author, RankingPlatform.QIDIAN, it.first, it.second) }
        return best
    }

    /** 番茄搜索接口（与内置番茄书源同一搜索源）：取 book_id + thumb_url 封面，直达内置番茄书源详情。 */
    private fun searchFanqieBook(workName: String, author: String): RankBookItem? {
        val url = "https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/?aid=1967&offset=0&q=" +
            java.net.URLEncoder.encode(workName, "UTF-8")
        val body = getText(url, UA_MOBILE, referer = "https://fanqienovel.com/")
        val arr = JsonParser.parseString(body).asJsonObject["data"]?.takeIf { it.isJsonObject }
            ?.asJsonObject?.get("ret_data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        var best: RankBookItem? = null
        var bestScore = 0
        var mismatchHint: Pair<String, String>? = null
        arr.forEach { el ->
            val o = runCatching { el.asJsonObject }.getOrNull() ?: return@forEach
            val id = o.s("book_id").ifBlank { o.s("bookId") }
            if (id.isBlank()) return@forEach
            val name = o.s("title").trim()
            val au = o.s("author").trim()
            val genre = o.s("genre")
            if (genre.isNotBlank() && genre != "0") return@forEach
            if (author.isNotBlank() && au.isNotBlank() && !sameAuthorName(au, author) && titleSimilar(name, workName)) {
                if (mismatchHint == null) mismatchHint = name to au
                return@forEach
            }
            val score = scoreMatch(name, au, workName, author, 0)
            if (score < MIN_MATCH_SCORE || score <= bestScore) return@forEach
            val cover = normalizeFanqieCover(o.s("thumb_url"))
            bestScore = score
            best = RankBookItem(
                id = "fanqie:$id",
                platform = RankingPlatform.FANQIE,
                name = name.ifBlank { workName },
                author = au.ifBlank { author },
                cover = cover,
                intro = o.s("abstract"),
                category = o.s("category"),
                resolvedBookUrl = "https://fanqienovel.com/api/book/info?bookId=$id",
                resolvedOrigin = FANQIE_SOURCE_URL,
                authorMismatch = au.isNotBlank() && au.trim() != author.trim(),
            )
        }
        if (best == null) mismatchHint?.let { recordAuthorHint(workName, author, RankingPlatform.FANQIE, it.first, it.second) }
        return best
    }

    /** 刺猬猫搜索列表（与内置刺猬猫书源同一接口）：取 book_id、真实封面与作者，直达目录页。 */
    private fun searchCiweimaoBook(workName: String, author: String): RankBookItem? {
        val url = "https://www.ciweimao.com/get-search-book-list/0-0-0-0-0-0/全部/" +
            java.net.URLEncoder.encode(workName, "UTF-8") + "/1"
        val html = getText(
            url, UA_DESKTOP,
            referer = "https://www.ciweimao.com/",
            headers = mapOf("X-Requested-With" to "XMLHttpRequest"),
        )
        val doc = Jsoup.parse(html)
        var best: RankBookItem? = null
        var bestScore = 0
        var mismatchHint: Pair<String, String>? = null
        doc.select("div.rank-book-list li[data-book-id], li[data-book-id]").forEach liLoop@{ li ->
            val id = li.attr("data-book-id").trim()
            if (id.isBlank()) return@liLoop
            val name = li.attr("data-book-name").ifBlank { li.selectFirst("p.tit a")?.text().orEmpty() }.trim()
            if (name.isBlank()) return@liLoop
            val authorLink = li.selectFirst("p a[href*=/reader/]") ?: li.selectFirst("a[href*=/reader/]")
            val au = authorLink?.text()?.trim().orEmpty()
            if (author.isNotBlank() && au.isNotBlank() && !sameAuthorName(au, author) && titleSimilar(name, workName)) {
                if (mismatchHint == null) mismatchHint = name to au
                return@liLoop
            }
            val score = scoreMatch(name, au, workName, author, 0)
            if (score < MIN_MATCH_SCORE || score <= bestScore) return@liLoop
            val cover = li.selectFirst("a.cover img")?.let { img ->
                img.attr("data-original").ifBlank { img.attr("src") }
            }.orEmpty().takeUnless { it.contains("transparent.png") }.orEmpty()
            val toc = "https://www.ciweimao.com/chapter-list/$id"
            bestScore = score
            best = RankBookItem(
                id = "ciweimao:$id",
                platform = RankingPlatform.CIWEIMIAO,
                name = name,
                author = au.ifBlank { author },
                cover = cover,
                intro = li.selectFirst("div.desc")?.text()?.trim().orEmpty(),
                resolvedBookUrl = toc,
                resolvedOrigin = CW_SOURCE_URL,
                resolvedTocUrl = toc,
                authorMismatch = au.isNotBlank() && au.trim() != author.trim(),
            )
        }
        if (best == null) mismatchHint?.let { recordAuthorHint(workName, author, RankingPlatform.CIWEIMIAO, it.first, it.second) }
        return best
    }

    /** 用已启用的内置/匹配书源做搜索解析（飞卢等）：返回带真实书源定位的条目。 */
    private suspend fun searchBuiltInSourceBook(
        workName: String,
        author: String,
        platform: RankingPlatform?,
        hints: List<String>,
    ): RankBookItem? {
        val parts = runCatching { bookSourceRepository.getAllTextEnabledPart() }.getOrDefault(emptyList())
        val sources = parts.mapNotNull { part -> runCatching { part.getBookSource() }.getOrNull() }
        val matched = if (hints.isEmpty()) sources else sources.filter { src ->
            hints.any { h ->
                src.bookSourceName.contains(h, ignoreCase = true) ||
                    src.bookSourceUrl.contains(h, ignoreCase = true) ||
                    src.searchUrl.orEmpty().contains(h, ignoreCase = true)
            }
        }
        if (matched.isEmpty()) return null
        var mismatchHint: Pair<String, String>? = null
        for (src in matched.sortedByDescending { it.weight }.take(2)) {
            val books = runCatching {
                withTimeoutOrNull(SOURCE_TIMEOUT_MS) { WebBook.searchBookAwait(src, workName) }
            }.getOrNull().orEmpty()
            if (books.isEmpty()) continue
            val best = books.maxByOrNull { scoreMatch(it.name, it.author, workName, author, src.weight) } ?: continue
            val sc = scoreMatch(best.name, best.author, workName, author, src.weight)
            if (sc < MIN_MATCH_SCORE) {
                if (mismatchHint == null) {
                    books.firstOrNull {
                        author.isNotBlank() && it.author.isNotBlank() && !sameAuthorName(it.author, author) &&
                            titleSimilar(it.name, workName)
                    }?.let { mismatchHint = it.name to it.author }
                }
                continue
            }
            return RankBookItem(
                id = "src:${best.bookUrl}",
                platform = platform ?: RankingPlatform.QIDIAN,
                name = best.name.ifBlank { workName },
                author = best.author.ifBlank { author },
                cover = best.coverUrl.orEmpty(),
                intro = best.intro.orEmpty(),
                category = best.kind.orEmpty(),
                resolvedBookUrl = best.bookUrl,
                resolvedOrigin = best.origin,
                resolvedTocUrl = best.tocUrl.takeIf { it.isNotBlank() },
                authorMismatch = best.author.isNotBlank() && best.author.trim() != author.trim(),
            )
        }
        mismatchHint?.let { recordAuthorHint(workName, author, platform, it.first, it.second) }
        return null
    }

    // ---------------- 书源发现榜兜底 / 书源榜列表 ----------------

    /** 用户已启用且带发现规则的书源，供「我的书源榜」固定与兜底。 */
    suspend fun userExploreSources(): List<RankSourceRank> = withContext(Dispatchers.IO) {
        val result = mutableListOf<RankSourceRank>()
        val sources = runCatching { bookSourceRepository.getAllEnabled() }.getOrDefault(emptyList())
        sources.forEach { source ->
            val raw = source.exploreUrl?.trim().orEmpty()
            if (raw.startsWith("[")) {
                runCatching {
                    val arr = JsonParser.parseString(raw).asJsonArray
                    arr.forEach { el ->
                        val o = el.asJsonObject
                        val title = o["title"]?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        val url = o["url"]?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        if (title.isNotBlank() && url.isNotBlank()) {
                            result.add(RankSourceRank(source.bookSourceUrl, source.bookSourceName, title, url))
                        }
                    }
                }
            }
        }
        result
    }

    private fun qidianKeywords(chart: String): List<String> = when (chart) {
        "yuepiao" -> listOf("月票")
        "hotsales" -> listOf("畅销")
        "readindex" -> listOf("阅读", "点击")
        "rec", "recom" -> listOf("推荐")
        "collect" -> listOf("收藏")
        "newbook" -> listOf("新书")
        "update" -> listOf("更新")
        else -> listOf("月票", "畅销", "阅读")
    }

    private suspend fun fetchFromBookSource(chart: String): List<RankBookItem>? {
        val sources = runCatching { bookSourceRepository.getAllTextEnabledPart() }.getOrDefault(emptyList())
        val keywords = qidianKeywords(chart)
        for (part in sources) {
            val partSource = runCatching { part.getBookSource() }.getOrNull() ?: continue
            val raw = partSource.exploreUrl?.trim().orEmpty()
            if (!raw.startsWith("[")) continue
            val entries = runCatching {
                JsonParser.parseString(raw).asJsonArray.mapNotNull { el ->
                    val o = el.asJsonObject
                    val title = o["title"]?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    val url = o["url"]?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    if (title.isNotBlank() && url.isNotBlank()) title to url else null
                }
            }.getOrNull() ?: continue
            val match = entries.firstOrNull { (title, url) ->
                keywords.any { title.contains(it) } && (url.contains("qidian") || url.startsWith("/"))
            } ?: continue
            val source = partSource
            val books = runCatching {
                withTimeoutOrNull(9000L) {
                    WebBook.exploreBookAwait(source, match.second, 1)
                }
            }.getOrNull() ?: continue
            val items = books.take(40).mapIndexed { idx, sb ->
                sb.toRankItem(RankingPlatform.QIDIAN, idx + 1)
            }
            if (items.isNotEmpty()) return items
        }
        return null
    }

    private fun SearchBook.toRankItem(platform: RankingPlatform, rank: Int): RankBookItem =
        RankBookItem(
            id = "src:${bookUrl}",
            platform = platform,
            name = name,
            author = author,
            cover = coverUrl.orEmpty(),
            intro = intro.orEmpty(),
            category = kind.orEmpty(),
            metricText = "",
            extra = if (rank > 0) "第 $rank 位" else "",
            fromSource = true,
            resolvedBookUrl = bookUrl,
            resolvedOrigin = origin,
            resolvedTocUrl = tocUrl,
        )

    // ---------------- 自动选源（最优一个源） ----------------

    private val healthPrefs = appContext.getSharedPreferences("book_source_health_v1", Context.MODE_PRIVATE)

    private fun recordHealth(sourceUrl: String, ok: Boolean, costMs: Long) {
        runCatching {
            val old = healthPrefs.getString(sourceUrl, null)?.let {
                JsonParser.parseString(it).asJsonObject
            }
            val okCount = (old?.get("ok")?.asInt ?: 0) + if (ok) 1 else 0
            val failCount = (old?.get("fail")?.asInt ?: 0) + if (ok) 0 else 1
            val totalMs = (old?.get("totalMs")?.asLong ?: 0L) + costMs
            val calls = (old?.get("calls")?.asInt ?: 0) + 1
            val json = com.google.gson.JsonObject().apply {
                addProperty("ok", okCount)
                addProperty("fail", failCount)
                addProperty("totalMs", totalMs)
                addProperty("calls", calls)
                addProperty("last", System.currentTimeMillis())
            }
            healthPrefs.edit().putString(sourceUrl, json.toString()).apply()
        }
    }

    private data class ResolvedEntry(
        val name: String = "",
        val author: String = "",
        val bookUrl: String = "",
        val origin: String = "",
        val originName: String = "",
        val coverUrl: String = "",
        val tocUrl: String = "",
        val intro: String = "",
        val savedAt: Long = 0L,
    )

    private fun resolveCacheKey(name: String, author: String): String =
        "rsv2|${normalizeTitle(name)}|${normalizeTitle(author)}"

    private fun readResolved(name: String, author: String): ResolvedEntry? = runCatching {
        val raw = prefs.getString(resolveCacheKey(name, author), null)
        if (raw.isNullOrBlank()) return@runCatching null
        val entry = gson.fromJson(raw, ResolvedEntry::class.java)
        if (entry == null || entry.bookUrl.isBlank() || entry.origin.isBlank()) return@runCatching null
        if (System.currentTimeMillis() - entry.savedAt > RESOLVE_CACHE_TTL_MS) return@runCatching null
        // 缓存条目也必须通过书名/作者匹配校验，避免历史误匹配被反复复用
        if (scoreMatch(entry.name, entry.author, name, author, 0) < MIN_MATCH_SCORE) return@runCatching null
        entry
    }.getOrNull()

    private fun saveResolved(name: String, author: String, book: SearchBook) {
        runCatching {
            val entry = ResolvedEntry(
                name = book.name,
                author = book.author,
                bookUrl = book.bookUrl,
                origin = book.origin,
                originName = book.originName,
                coverUrl = book.coverUrl.orEmpty(),
                tocUrl = book.tocUrl,
                intro = book.intro.orEmpty(),
                savedAt = System.currentTimeMillis(),
            )
            prefs.edit().putString(resolveCacheKey(name, author), gson.toJson(entry)).apply()
        }
    }

    private fun ResolvedEntry.toSearchBook(): SearchBook = SearchBook(
        bookUrl = bookUrl,
        origin = origin,
        originName = originName,
        name = name,
        author = author,
        coverUrl = coverUrl.ifBlank { null },
        tocUrl = tocUrl,
        intro = intro.ifBlank { null },
    )

    private fun readHealth(sourceUrl: String): Pair<Int, Int> = runCatching {
        val raw = healthPrefs.getString(sourceUrl, null)
        if (raw.isNullOrBlank()) return@runCatching (0 to 0)
        val o = JsonParser.parseString(raw).asJsonObject
        (o.get("ok")?.asInt ?: 0) to (o.get("calls")?.asInt ?: 0)
    }.getOrDefault(0 to 0)

    private fun resolveCandidates(
        sources: List<BookSource>,
        platform: RankingPlatform? = null,
    ): List<BookSource> {
        // 平台专属书源（飞卢/刺猬猫/起点/番茄）在「书源健康度」上没有历史可参考，
        // 如果只按健康度排序，它们会被挤到前 8 之外，导致该榜单的书永远定位不到。
        val platformHints = when (platform) {
            RankingPlatform.CIWEIMIAO -> listOf("ciweimao", "刺猬猫")
            RankingPlatform.FEILU -> listOf("faloo", "飞卢")
            RankingPlatform.QIDIAN -> listOf("qidian", "起点")
            RankingPlatform.FANQIE -> listOf("fanqie", "番茄", "fqnovel")
            null -> emptyList()
        }
        val scored = ArrayList<Pair<BookSource, Float>>(sources.size)
        sources.forEach { src ->
            val searchUrl = src.searchUrl.orEmpty()
            val searchRule = src.ruleSearch?.toString().orEmpty()
            val contentRule = src.ruleContent?.toString().orEmpty()
            // 跳过搜索规则会弹出内置浏览器做人工验证的源（如部分起点源会弹 cookie 验证），
            // 否则自动选源会打断用户。
            val needsBrowser = runCatching {
                searchRule.contains("startBrowser", ignoreCase = true) ||
                    searchUrl.contains("startBrowser", ignoreCase = true)
            }.getOrDefault(false)
            // 跳过「书源合集/导航/推广」类空壳源：没有搜索或正文规则、只弹提示或跳浏览器
            val isShellOrNav = searchUrl.isBlank() ||
                searchRule.isBlank() || searchRule == "{}" ||
                contentRule.isBlank() || contentRule == "{}" ||
                searchUrl.contains("space.bilibili.com", ignoreCase = true) ||
                searchUrl.contains("qm.qq.com", ignoreCase = true)
            if (needsBrowser || isShellOrNav) return@forEach
            val (ok, calls) = readHealth(src.bookSourceUrl)
            val rate = if (calls > 0) ok.toFloat() / calls else 0.5f
            val platformMatched = platformHints.any { hint ->
                src.bookSourceName.contains(hint, ignoreCase = true) ||
                    src.bookSourceUrl.contains(hint, ignoreCase = true) ||
                    searchUrl.contains(hint, ignoreCase = true)
            }
            val platformBoost = if (platformMatched) PLATFORM_BOOST else 0f
            scored.add(src to (platformBoost + rate * 100f + src.weight.coerceIn(-50, 50) * 0.2f))
        }
        return scored.sortedByDescending { it.second }.map { it.first }.take(MAX_RESOLVE_CANDIDATES)
    }

    /**
     * 并发在所有可用书源中查这本书，按匹配度/响应耗时/书源权重选最优。
     *
     * 速度优化：
     * 1. 同一本书（书名+作者归一化）的解析结果缓存 7 天，二次点击直接命中，不再全源搜索；
     * 2. 候选按「书源健康度（选源成功率）→ 权重」排序，只并发前 8 个；
     * 3. 流式返回：任一源「书名+作者双命中」立刻返回并取消其余请求，不等最慢源；
     *    若只有弱命中，则在 600ms 窗口内收集更高分结果后取最优。
     */
    suspend fun resolveBestSource(
        name: String,
        author: String,
        platform: RankingPlatform? = null,
    ): SearchBook? {
        if (name.isBlank()) return null
        val parts = runCatching { bookSourceRepository.getAllTextEnabledPart() }.getOrDefault(emptyList())
        if (parts.isEmpty()) return null
        val sources = parts.mapNotNull { part -> runCatching { part.getBookSource() }.getOrNull() }
        if (sources.isEmpty()) return null
        // 1. 解析缓存命中（确认书源仍启用，否则重搜）
        val enabledOrigins = sources.mapTo(HashSet()) { it.bookSourceUrl }
        readResolved(name, author)?.takeIf { it.origin in enabledOrigins }?.let { entry ->
            return entry.toSearchBook()
        }
        val candidates = resolveCandidates(sources, platform)
        if (candidates.isEmpty()) return null
        val channel = Channel<Pair<SearchBook, Int>>(Channel.UNLIMITED)
        val fullMatchScore = if (author.isBlank()) 100 else 130
        return supervisorScope {
            val jobs = candidates.map { source ->
                launch(Dispatchers.IO) {
                    val start = System.currentTimeMillis()
                    val books = runCatching {
                        withTimeoutOrNull(SOURCE_TIMEOUT_MS) { WebBook.searchBookAwait(source, name) }
                    }.getOrNull()
                    if (!isActive) return@launch
                    val cost = System.currentTimeMillis() - start
                    recordHealth(source.bookSourceUrl, !books.isNullOrEmpty(), cost)
                    if (books.isNullOrEmpty()) return@launch
                    val best = books.maxByOrNull { scoreMatch(it.name, it.author, name, author, source.weight) } ?: return@launch
                    val bestScore = scoreMatch(best.name, best.author, name, author, source.weight)
                    // 仅靠包含匹配且作者完全对不上（<70）不算命中，宁可不进详情也不进错书
                    if (bestScore < MIN_MATCH_SCORE) return@launch
                    channel.trySend(best to bestScore)
                }
            }
            try {
                val first = withTimeoutOrNull(TOTAL_TIMEOUT_MS) { channel.receive() } ?: return@supervisorScope null
                var best = first
                if (best.second < fullMatchScore) {
                    val deadline = System.currentTimeMillis() + EXTRA_WINDOW_MS
                    while (true) {
                        val remain = deadline - System.currentTimeMillis()
                        if (remain <= 0) break
                        val next = withTimeoutOrNull(remain) { channel.receive() } ?: break
                        if (next.second > best.second) best = next
                        if (best.second >= fullMatchScore) break
                    }
                }
                saveResolved(name, author, best.first)
                best.first
            } finally {
                jobs.forEach { it.cancel() }
                channel.close()
            }
        }
    }

    private fun normalizeTitle(raw: String): String {
        val lowered = raw.lowercase()
        // 去掉「（校对版）/（全本）/(1)/【精校】」这类括号备注，避免影响书名比对
        val stripped = lowered
            .replace(Regex("[（(\\[【][^）)\\]】]*[）)\\]】]"), "")
            .ifBlank { lowered }
        return stripped.replace(Regex("[\\s\\p{Z}\\p{P}\\p{S}·・，。！？、；：“”‘’（）()【】\\[\\]《》〈〉—\\-…~]"), "")
    }

    private fun scoreMatch(
        gotName: String,
        gotAuthor: String,
        wantName: String,
        wantAuthor: String,
        weight: Int,
    ): Int {
        val n = normalizeTitle(wantName)
        val g = normalizeTitle(gotName)
        if (n.isEmpty() || g.isEmpty()) return 0
        val titleScore = when {
            g == n -> 100
            g.contains(n) || n.contains(g) -> {
                // 包含匹配要求长度接近：「神通者」不能匹配到「火影：忍界的法术神通者」
                val short = minOf(g.length, n.length)
                val long = maxOf(g.length, n.length)
                if (short * 10 >= long * 6) 70 else return 0
            }
            else -> return 0
        }
        var score = titleScore
        if (wantAuthor.isNotBlank()) {
            val wa = wantAuthor.trim()
            val ga = gotAuthor.trim()
            // 作者不符直接判为不匹配：同名书不少（例如起点的书遇到番茄的同名书），
            // 旧逻辑只扣 15 分仍高于阈值，会把别的作者的同名作品当成目标书。
            if (ga.isNotEmpty() && !sameAuthorName(ga, wa)) return 0
            when {
                ga == wa -> score += 45
                ga.isNotEmpty() -> score += 25
            }
        }
        score += (weight / 10).coerceIn(-3, 8)
        return score
    }

    /** 书名是否高度相似（与 scoreMatch 的书名段同一口径）。 */
    private fun titleSimilar(gotName: String, wantName: String): Boolean {
        val n = normalizeTitle(wantName)
        val g = normalizeTitle(gotName)
        if (n.isEmpty() || g.isEmpty()) return false
        if (g == n) return true
        if (g.contains(n) || n.contains(g)) {
            val short = minOf(g.length, n.length)
            val long = maxOf(g.length, n.length)
            return short * 10 >= long * 6
        }
        return false
    }

    /** 作者名是否视为同一人：完全一致，或长度 ≥2 的互相包含（「云巅之游」↔「云巅之游鱼」）。 */
    private fun sameAuthorName(got: String, want: String): Boolean {
        val x = got.trim()
        val y = want.trim()
        if (x.isEmpty() || y.isEmpty()) return false
        if (x == y) return true
        return minOf(x.length, y.length) >= 2 && (x.contains(y) || y.contains(x))
    }

    private fun authorHintKey(workName: String, author: String, platform: RankingPlatform?): String =
        "hw|${platform?.name.orEmpty()}|${normalizeTitle(workName)}|${normalizeTitle(author)}"

    /** 记录「同名书但作者不符」的提示（按 平台|书名|作者 存 prefs），UI 在作品卡上提示用户。 */
    private fun recordAuthorHint(
        workName: String,
        author: String,
        platform: RankingPlatform?,
        candidateName: String,
        candidateAuthor: String,
    ) {
        if (author.isBlank() || candidateAuthor.isBlank()) return
        val text = "同名书《${candidateName.ifBlank { workName }}》作者：$candidateAuthor，与 $author 不符，未采用"
        runCatching { authorWorkPrefs.edit().putString(authorHintKey(workName, author, platform), text).apply() }
    }

    /** 读取某作品「同名书作者不符」的提示文本；无则 null。 */
    fun authorWorkHint(workName: String, author: String, platform: RankingPlatform?): String? {
        return runCatching { authorWorkPrefs.getString(authorHintKey(workName, author, platform), null) }.getOrNull()
    }

    // ---------------- 杂项 ----------------

    private fun parseCount(raw: String): Long {
        val t = raw.trim().replace(",", "")
        if (t.isEmpty()) return 0L
        val num = Regex("([\\d.]+)").find(t)?.groupValues?.get(1)?.toDoubleOrNull() ?: return 0L
        return when {
            t.contains("亿") -> (num * 100_000_000L).toLong()
            t.contains("万") -> (num * 10_000L).toLong()
            else -> num.toLong()
        }
    }

    private fun parseMetric(text: String): Long = parseCount(text)

    private fun formatReadCount(count: Long): String = when {
        count >= 100_000_000L -> "%.1f 亿在讀".format(count / 100_000_000.0)
        count >= 10_000L -> "%.1f 万在讀".format(count / 10_000.0)
        count > 0 -> "$count 在读"
        else -> ""
    }.replace("在讀", "在读")

    private fun formatMetricNumber(value: Long): String = when {
        value >= 100_000_000L -> "%.1f 亿".format(value / 100_000_000.0)
        value >= 10_000L -> "%.1f 万".format(value / 10_000.0)
        else -> value.toString()
    }

    private fun formatWordCount(words: Long): String = when {
        words >= 10_000L -> "%.1f 万字".format(words / 10_000.0)
        else -> "$words 字"
    }

    fun cachedAt(platform: RankingPlatform, chart: String, category: String, gender: String): Long =
        prefs.getLong("${cacheKey(platform, chart, category, gender)}_at", 0L)
}
