package io.legado.app.ui.main.rankings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import splitties.init.appCtx
import java.io.File

/**
 * 作者榜与十二天王的内置资料。
 *
 * 数据来源：
 * - 起点白金 / 大神作家：阅文「白金大神」官方名单页（www.qidian.com/dashen/authors/），
 *   含晋升年份、官方头像、官方简介与全部作品；
 * - 十二天王：2016–2026 共 11 届完整名单（称号 + 作者 + 代表作），并自动关联作家的官方头像与全部作品；
 * - 番茄作家榜：殿堂作家 / 金番作家（公开名单）。
 * 榜单原始数据存放在 assets/rankings/authors.json，由脚本按官方页面整理生成，首次访问时懒加载解析；
 * App 内每日 07:30 自动抓取官方页面后把最新白金/大神名单落盘到 filesDir/rankings/authors_live.json，
 * 读取时优先用这份实时数据，未更新过则回退内置 assets。
 */
object RankingAuthors {

    private const val ASSET_PATH = "rankings/authors.json"
    private const val LIVE_FILE = "rankings/authors_live.json"

    private data class QidianEntry(
        val name: String,
        val year: Int,
        val subYear: Int,
        val avatar: String,
        val intro: String,
        val works: List<String>,
    )

    private class Loaded(
        val platinumAuthors: List<RankingAuthor>,
        val masterAuthors: List<RankingAuthor>,
        val annual: List<AnnualEdition>,
        val byName: Map<String, RankingAuthor>,
    )

    @Volatile
    private var loadedCache: Loaded? = null

    @Volatile
    private var liveUpdatedAtMs: Long = 0L

    private val _liveVersion = MutableStateFlow(0L)

    /** 实时数据版本号：每日自动刷新写入新数据后 +1，界面可收集它触发重组。 */
    val liveVersion: StateFlow<Long> = _liveVersion

    private fun loaded(): Loaded {
        loadedCache?.let { return it }
        return synchronized(this) {
            loadedCache ?: loadData().also { loadedCache = it }
        }
    }

    /** App 内每日定时刷新落盘的作者榜数据文件（不存在时只用内置 assets）。 */
    fun liveFile(ctx: Context = appCtx.applicationContext): File = File(ctx.filesDir, LIVE_FILE)

    /** 实时榜单最近一次 App 内自动更新的时间（0 = 尚未在 App 内更新过，仍用内置数据）。 */
    fun liveUpdatedAt(): Long {
        loaded()
        return liveUpdatedAtMs
    }

    /** 每日自动刷新写入新数据后调用，下次读取重新解析并通知界面刷新。 */
    fun reload() {
        synchronized(this) {
            loadedCache = null
        }
        _liveVersion.value = _liveVersion.value + 1
    }

    /** 作家主页共用数据：把作家榜条目与历年十二天王合并检索；非起点作家（番茄/飞卢/刺猬猫聚合榜）也在这里查。 */
    fun findAuthor(name: String): RankingAuthor? {
        val key = name.trim()
        if (key.isEmpty()) return null
        loaded().byName[key]?.let { return it }
        fanqieBoards().forEach { b -> b.authors.firstOrNull { it.name == key }?.let { return it } }
        feiluBoards().forEach { b -> b.authors.firstOrNull { it.name == key }?.let { return it } }
        aggregatedBoards().firstNotNullOfOrNull { b -> b.authors.firstOrNull { it.name == key } }?.let { return it }
        return bestLooseAuthor(key)?.first
    }

    /** 作者所属平台（用于按平台解析作品封面 / 书源）；查不到返回 null。 */
    fun platformOfAuthor(name: String): RankingPlatform? {
        val key = name.trim()
        if (key.isEmpty()) return null
        if (loaded().byName.containsKey(key)) return RankingPlatform.QIDIAN
        if (fanqieBoards().any { b -> b.authors.any { it.name == key } }) return RankingPlatform.FANQIE
        if (feiluBoards().any { b -> b.authors.any { it.name == key } }) return RankingPlatform.FEILU
        aggregatedBoards().forEach { b ->
            if (b.authors.any { it.name == key }) {
                return if (b.key == "ciweimao_agg") RankingPlatform.CIWEIMIAO else RankingPlatform.FEILU
            }
        }
        return bestLooseAuthor(key)?.second
    }

    /** 按书源 origin（如 https://xdian.com#内置）判断书所属平台；判断不了返回 null。 */
    fun platformOfOrigin(origin: String?): RankingPlatform? {
        val o = origin.orEmpty().lowercase()
        if (o.isBlank()) return null
        return when {
            o.contains("qidian") || o.contains("xdian") || o.contains("yuewen") -> RankingPlatform.QIDIAN
            o.contains("fanqie") || o.contains("snssdk") -> RankingPlatform.FANQIE
            o.contains("ciweimiao") || o.contains("ciweimao") -> RankingPlatform.CIWEIMIAO
            o.contains("faloo") || o.contains("feilu") -> RankingPlatform.FEILU
            else -> null
        }
    }

    /** 精确找不到时按宽松匹配（书详情页作者笔名与档案写法略有出入，如「云巅之游」↔「云巅之游鱼」）。 */
    private fun bestLooseAuthor(key: String): Pair<RankingAuthor, RankingPlatform>? {
        var best: Pair<RankingAuthor, RankingPlatform>? = null
        var bestScore = 0
        fun consider(a: RankingAuthor, p: RankingPlatform) {
            val sc = looseMatchScore(a.name, key)
            if (sc > bestScore) {
                bestScore = sc
                best = a to p
            }
        }
        loaded().platinumAuthors.forEach { consider(it, RankingPlatform.QIDIAN) }
        loaded().masterAuthors.forEach { consider(it, RankingPlatform.QIDIAN) }
        fanqieBoards().forEach { b -> b.authors.forEach { consider(it, RankingPlatform.FANQIE) } }
        feiluBoards().forEach { b -> b.authors.forEach { consider(it, RankingPlatform.FEILU) } }
        aggregatedBoards().forEach { b ->
            val p = if (b.key == "ciweimao_agg") RankingPlatform.CIWEIMIAO else RankingPlatform.FEILU
            b.authors.forEach { consider(it, p) }
        }
        return best
    }

    private fun looseMatchScore(candidate: String, query: String): Int {
        val c = candidate.trim()
        val q = query.trim()
        if (c.isEmpty() || q.isEmpty() || c == q) return 0
        if (q.length >= 3 && (c.startsWith(q) || q.startsWith(c))) {
            return 90 - kotlin.math.abs(c.length - q.length).coerceAtMost(30)
        }
        if (q.length >= 4 && (c.contains(q) || q.contains(c))) {
            return 70 - kotlin.math.abs(c.length - q.length).coerceAtMost(30)
        }
        return 0
    }

    /**
     * 刺猬猫 / 飞卢聚合热度作家榜：由 RankingRepository 拉取官方作品榜聚合后落盘在
     * `ranking_author_agg_v1`（agg_v4|平台）。这里读回作者列表（含作品封面与书源信息），
     * 让「作品详情页 → 点作者 → 作者详情页」对非起点作家也能列出全部作品。
     */
    private fun aggregatedBoards(): List<RankingAuthorBoard> = runCatching {
        val prefs = appCtx.getSharedPreferences("ranking_author_agg_v1", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        listOf("agg_v4|CIWEIMIAO", "agg_v4|FEILU").mapNotNull { key ->
            val raw = prefs.getString(key, null) ?: return@mapNotNull null
            val at = prefs.getLong("${key}_at", 0L)
            if (at > 0 && now - at > 7L * 24 * 3600 * 1000) return@mapNotNull null
            val o = JSONObject(raw)
            val arr = o.optJSONArray("authors") ?: return@mapNotNull null
            val authors = ArrayList<RankingAuthor>(arr.length())
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val name = a.optString("name").trim()
                if (name.isBlank()) continue
                val worksArr = a.optJSONArray("works")
                val works = ArrayList<String>()
                if (worksArr != null) {
                    for (k in 0 until worksArr.length()) {
                        val w = worksArr.optString(k).trim()
                        if (w.isNotBlank()) works.add(w)
                    }
                }
                val itemsArr = a.optJSONArray("workItems")
                val workItems = ArrayList<RankingAuthorWork>()
                if (itemsArr != null) {
                    for (k in 0 until itemsArr.length()) {
                        val wi = itemsArr.optJSONObject(k) ?: continue
                        val wn = wi.optString("name").trim()
                        if (wn.isBlank()) continue
                        workItems.add(
                            RankingAuthorWork(
                                name = wn,
                                cover = wi.optString("cover"),
                                bookUrl = wi.optString("bookUrl"),
                                origin = wi.optString("origin"),
                                tocUrl = wi.optString("tocUrl"),
                            )
                        )
                    }
                }
                authors.add(
                    RankingAuthor(
                        name = name,
                        badge = a.optString("badge"),
                        bio = a.optString("bio"),
                        works = works,
                        title = a.optString("title"),
                        avatar = a.optString("avatar"),
                        workItems = workItems,
                    )
                )
            }
            RankingAuthorBoard(
                key = o.optString("key"),
                title = o.optString("title"),
                subtitle = o.optString("subtitle"),
                authors = authors,
                description = o.optString("description"),
                accent = o.optLong("accent", 0L),
                accentEnd = o.optLong("accentEnd", 0L),
                badgeLabel = o.optString("badgeLabel"),
                footer = o.optString("footer"),
            )
        }
    }.getOrDefault(emptyList())

    fun allBoards(): List<RankingAuthorBoard> = qidianBoards() + fanqieBoards() + feiluBoards()

    fun qidianBoards(): List<RankingAuthorBoard> = listOf(platinumBoard, masterBoard)

    fun fanqieBoards(): List<RankingAuthorBoard> = listOf(fanqieHallBoard, fanqieGoldBoard)

    /** 飞卢「大神作家榜」：来自飞卢官方大神作家档案页（assets/rankings/feilu_gurus.json）。 */
    fun feiluBoards(): List<RankingAuthorBoard> = listOfNotNull(feiluGuruBoard)

    /** 按 key 查榜（作者主页用于取同榜作家）。 */
    fun findBoard(key: String): RankingAuthorBoard? = allBoards().firstOrNull { it.key == key }

    private val feiluGuruBoard: RankingAuthorBoard? by lazy { loadFeiluGuruBoard() }

    private fun loadFeiluGuruBoard(): RankingAuthorBoard? {
        val root = runCatching {
            val text = appCtx.assets.open("rankings/feilu_gurus.json").bufferedReader().use { it.readText() }
            JSONObject(text)
        }.getOrNull() ?: return null
        val arr = root.optJSONArray("gurus") ?: return null
        val authors = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                if (name.isBlank()) continue
                val tagline = o.optString("tagline").trim()
                val points = o.optDouble("points", 0.0)
                val fans = o.optInt("fans", 0)
                val worksArr = o.optJSONArray("works")
                val works = buildList {
                    if (worksArr != null) {
                        for (k in 0 until worksArr.length()) {
                            val w = worksArr.optString(k).trim()
                            if (w.isNotBlank()) add(w)
                        }
                    }
                }
                val badge = if (tagline.contains("新锐")) "新锐大神作家" else "大神作家"
                val stats = buildList {
                    if (points > 0) add("大神点数 ${points} 万点")
                    if (fans > 0) add("粉丝 $fans 人")
                    if (works.isNotEmpty()) add("作品 ${o.optInt("worksCount", works.size)} 部")
                }.joinToString(" · ")
                val bioText = listOf(
                    tagline.takeIf { it.isNotBlank() && !it.startsWith("飞卢大神作家") && !it.startsWith("飞卢新锐") }
                        ?.let { "官方头衔：$it。" }.orEmpty(),
                    o.optString("bio").trim(),
                    stats.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty(),
                ).joinToString(" ").trim()
                add(
                    RankingAuthor(
                        name = name,
                        badge = badge,
                        title = tagline.ifBlank { "飞卢大神作家" },
                        bio = bioText,
                        works = works.take(10),
                        reason = stats,
                    )
                )
            }
        }
        if (authors.isEmpty()) return null
        return RankingAuthorBoard(
            key = "feilu_guru",
            title = "飞卢大神作家榜",
            subtitle = "飞卢官方大神作家档案 · 按大神点数排序",
            authors = authors,
            description = "收录飞卢官方「大神作家」档案页公开的 ${authors.size} 位签约大神作家，按官方大神点数（万点）由高到低排列；头衔、简介与全部作品据官方档案整理。",
            accent = 0xFF1D2433,
            accentEnd = 0xFFB8893D,
            badgeLabel = "飞卢大神作家",
            footer = "资料据飞卢官方大神作家档案整理 · 按官方大神点数排序",
        )
    }

    /** 十二天王历届（2026 → 2016，共 11 届）。 */
    fun annualEditions(): List<AnnualEdition> = loaded().annual

    private val platinumBoard: RankingAuthorBoard
        get() {
        val authors = loaded().platinumAuthors
        return RankingAuthorBoard(
            key = "qidian_platinum",
            title = "白金作者榜",
            subtitle = "阅文签约作家最高荣誉 · 官方全名单",
            description = "阅文集团签约作家的最高荣誉身份，综合创作实力、作品影响力与读者口碑评定。收录阅文官方「白金大神」名单全部 ${authors.size} 位白金作家，含晋升年份、真人头像与全部作品，不排名次。",
            accent = 0xFF8E1B12,
            accentEnd = 0xFFE8A33A,
            badgeLabel = "阅文白金作家",
            authors = authors,
        )
    }

    private val masterBoard: RankingAuthorBoard
        get() {
        val authors = loaded().masterAuthors
        return RankingAuthorBoard(
            key = "qidian_master",
            title = "大神作者榜",
            subtitle = "阅文签约大神作家 · 官方全名单",
            description = "阅文集团签约大神作家，是白金作家之后的实力派荣誉梯队，多位作家由十二天王晋升而来。收录阅文官方「白金大神」名单全部 ${authors.size} 位大神作家，含晋升年份、真人头像与全部作品，不排名次。",
            accent = 0xFF7A2E1B,
            accentEnd = 0xFFD9A24A,
            badgeLabel = "阅文大神作家",
            authors = authors,
        )
    }

    private fun yearLabel(year: Int): String = if (year > 0) "$year 年" else "2017 年及以前"

    private fun annualTitle(year: Int): String =
        if (year >= 2023) "$year 网络文学榜样作家 · 十二天王" else "$year 届 · 十二天王"

    private fun loadData(): Loaded {
        val empty = Loaded(emptyList(), emptyList(), emptyList(), emptyMap())
        val root = runCatching {
            val text = appCtx.assets.open(ASSET_PATH).bufferedReader().use { it.readText() }
            JSONObject(text)
        }.getOrNull()
        // App 内每日定时抓取落盘的实时名单（没有或损坏时只用内置 assets）
        val live = runCatching {
            val f = liveFile()
            if (!f.exists()) return@runCatching null
            JSONObject(f.readText(Charsets.UTF_8))
        }.getOrNull()
        liveUpdatedAtMs = live?.optLong("updatedAt", 0L) ?: 0L
        if (root == null && live == null) return empty

        val platinumArr = live?.optJSONArray("platinum")?.takeIf { it.length() > 0 }
            ?: root?.optJSONArray("platinum")
        val mastersArr = live?.optJSONArray("masters")?.takeIf { it.length() > 0 }
            ?: root?.optJSONArray("masters")
        val extraArr = live?.optJSONArray("extra")?.takeIf { it.length() > 0 }
            ?: root?.optJSONArray("extra")

        // extra：十二天王中暂未进入白金 / 大神名单的作家（官方头像、简介与全部作品来自其起点作家页）
        val qidianByName = buildMap {
            parseQidian(extraArr).forEach { put(it.name, it) }
            parseQidian(platinumArr).forEach { put(it.name, it) }
            parseQidian(mastersArr).forEach { put(it.name, it) }
        }

        val platinumAuthors = parseQidian(platinumArr).map { e ->
            RankingAuthor(
                name = e.name,
                badge = "白金作家",
                title = buildString {
                    append(yearLabel(e.year))
                    append("晋升白金")
                    if (e.subYear > 0) append(" · ${e.subYear} 年晋升大神")
                },
                bio = e.intro,
                works = e.works,
                avatar = e.avatar,
                year = e.year.takeIf { it > 0 },
            )
        }
        val masterAuthors = parseQidian(mastersArr).map { e ->
            RankingAuthor(
                name = e.name,
                badge = "大神作家",
                title = "${yearLabel(e.year)}晋升大神 · 阅文大神作家",
                bio = e.intro,
                works = e.works,
                avatar = e.avatar,
                year = e.year.takeIf { it > 0 },
            )
        }

        val annual = buildList {
            val arr = root?.optJSONArray("annual") ?: return@buildList
            for (i in 0 until arr.length()) {
                val y = arr.optJSONObject(i) ?: continue
                val year = y.optInt("year", 0)
                if (year <= 0) continue
                val items = y.optJSONArray("items") ?: continue
                val authors = buildList {
                    for (j in 0 until items.length()) {
                        val item = items.optJSONObject(j) ?: continue
                        val name = item.optString("name").trim()
                        if (name.isBlank()) continue
                        val title = item.optString("title").trim()
                        val work = item.optString("work").trim()
                        val curatedReason = item.optString("reason").trim()
                        val q = qidianByName[name]
                        val works = buildList {
                            if (work.isNotBlank()) add(work)
                            q?.works?.forEach { w -> if (w !in this) add(w) }
                        }
                        add(
                            RankingAuthor(
                                name = name,
                                badge = "$year 十二天王",
                                title = title,
                                bio = q?.intro.orEmpty(),
                                works = works,
                                year = year,
                                reason = curatedReason.ifBlank {
                                    val shortTitle = title.removePrefix(year.toString()).trim().ifBlank { title }
                                    if (shortTitle.isNotBlank() && work.isNotBlank()) {
                                        "获评 $year 届「$shortTitle」称号，代表作《$work》。"
                                    } else {
                                        ""
                                    }
                                },
                                avatar = q?.avatar.orEmpty(),
                            )
                        )
                    }
                }
                if (authors.isNotEmpty()) {
                    add(AnnualEdition(year = year, title = annualTitle(year), authors = authors))
                }
            }
        }.sortedByDescending { it.year }

        val byName = buildMap {
            annual.flatMap { it.authors }.forEach { put(it.name, it) }
            platinumAuthors.forEach { put(it.name, it) }
            masterAuthors.forEach { put(it.name, it) }
        }
        return Loaded(platinumAuthors, masterAuthors, annual, byName)
    }

    private fun parseQidian(arr: JSONArray?): List<QidianEntry> {
        if (arr == null) return emptyList()
        val out = ArrayList<QidianEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            if (name.isBlank()) continue
            val worksArr = o.optJSONArray("works")
            val works = buildList {
                if (worksArr != null) {
                    for (k in 0 until worksArr.length()) {
                        val w = worksArr.optString(k).trim()
                        if (w.isNotBlank()) add(w)
                    }
                }
            }
            out += QidianEntry(
                name = name,
                year = o.optInt("year", 0),
                subYear = o.optInt("subYear", 0),
                avatar = o.optString("avatar").trim(),
                intro = o.optString("intro").trim(),
                works = works,
            )
        }
        return out
    }

    /**
     * 番茄小说「殿堂作家」：平台最高级别作家荣誉（公开资料：番茄小说官方作家荣誉页）。
     * 2026 年新晋：天蚕土豆；其余为长期在列的殿堂作家。
     */
    private val fanqieHallBoard = RankingAuthorBoard(
        key = "fanqie_hall",
        title = "番茄殿堂作家",
        subtitle = "番茄小说作家最高荣誉 · 全部作品",
        description = "番茄小说授予长期深耕、作品影响力突出的签约作家的最高荣誉等级，由平台按年度评定。不排名次，按公开名单收录，点开可看人物档案与全部作品。",
        accent = 0xFF9A3412,
        accentEnd = 0xFFF59E0B,
        badgeLabel = "番茄殿堂作家",
        authors = listOf(
            RankingAuthor(
                name = "空留",
                badge = "番茄殿堂作家",
                title = "殿堂作家 · 古言代表作家",
                bio = "番茄小说殿堂作家，代表作《惜花芷》《惹金枝》等多部作品已改编为影视剧。",
                works = listOf("惜花芷", "惹金枝"),
            ),
            RankingAuthor(
                name = "杀虫队队员",
                badge = "番茄殿堂作家",
                title = "殿堂作家 · 悬疑脑洞代表作家",
                bio = "番茄小说殿堂作家，代表作《十日终焉》长期位居番茄巅峰榜前列，是悬疑脑洞品类的现象级作品。",
                works = listOf("十日终焉"),
            ),
            RankingAuthor(
                name = "三九音域",
                badge = "番茄殿堂作家",
                title = "殿堂作家 · 都市高武代表作家",
                bio = "番茄小说殿堂作家，代表作《我在精神病院学斩神》为都市高武现象级作品，已进行多形态改编。",
                works = listOf("我在精神病院学斩神"),
            ),
            RankingAuthor(
                name = "天蚕土豆",
                badge = "番茄殿堂作家",
                title = "2026 新晋 · 殿堂作家",
                bio = "中国作家协会第十届全国委员会委员、浙江省网络作家协会副主席，曾获第六届茅盾新人奖·网络文学奖，作品多次入选中国网络文学影响力榜。2026 年晋升番茄小说殿堂作家。",
                works = listOf("神通者", "斗破苍穹", "武动乾坤", "大主宰", "元尊", "万相之王"),
                year = 2026,
                reason = "2026 年新晋殿堂作家。年度新作《神通者》上线仅五日阅读用户突破千万，蝉联阅读榜 Top1、巅峰榜 Top3。",
            ),
            RankingAuthor(
                name = "燕北",
                badge = "番茄殿堂作家",
                title = "殿堂作家",
                bio = "番茄小说殿堂作家，代表作《天神殿》。",
                works = listOf("天神殿"),
            ),
        ),
    )

    /**
     * 番茄小说「金番作家」：每年由平台评审晋级的人气实力作家（公开资料：番茄官方金番作家名单）。
     * 2026 年新晋：不要大脑要小脑、奶糖酥、微微的薇、煮熟的来福鸽。
     */
    private val fanqieGoldBoard = RankingAuthorBoard(
        key = "fanqie_gold",
        title = "番茄金番作家",
        subtitle = "年度评审晋级 · 人气实力作家",
        description = "番茄小说金番作家由平台评审团队按作品质量、人气与变现能力年度评定晋级，是番茄作家荣誉体系的中坚力量。不排名次，按公开名单收录，点开可看人物档案与全部作品。",
        accent = 0xFFB45309,
        accentEnd = 0xFFFBBF24,
        badgeLabel = "番茄金番作家",
        authors = listOf(
            RankingAuthor(
                name = "不要大脑要小脑",
                badge = "番茄金番作家",
                title = "2026 新晋 · 年度人气作者男频 Top1",
                bio = "90 后作家，番茄小说 2026 年度人气作者男频 Top1，擅长群像权谋与大故事背景设定。",
                works = listOf("序列：吃神者"),
                year = 2026,
                reason = "2026 年新晋金番作家。代表作《序列：吃神者》累计阅读用户超千万，为番茄小说 2026 年度人气作者男频 Top1。",
            ),
            RankingAuthor(
                name = "奶糖酥",
                badge = "番茄金番作家",
                title = "2026 新晋 · 现言作家",
                bio = "番茄现言作家，文风细腻温暖，善于在日常生活中捕捉真实的情感脉络，始终坚信“文字总有温度”。",
                works = listOf("溯雨信笺", "甜雾"),
                year = 2026,
                reason = "2026 年新晋金番作家。代表作《溯雨信笺》《甜雾》等多部作品已出版上市、改编高热度短剧，多次登上巅峰榜前列与分类榜 Top1。",
            ),
            RankingAuthor(
                name = "微微的薇",
                badge = "番茄金番作家",
                title = "2026 新晋 · 历史作家",
                bio = "番茄历史作家，文风细腻诙谐、干净利落，有烟火气，致力构建自己的历史题材网文宇宙。",
                works = listOf("喜唐", "余明", "欢宋"),
                year = 2026,
                reason = "2026 年新晋金番作家。代表作《喜唐》《余明》《欢宋》，其中《余明》五次登上番茄小说巅峰榜。",
            ),
            RankingAuthor(
                name = "煮熟的来福鸽",
                badge = "番茄金番作家",
                title = "2026 新晋 · 玄幻作家",
                bio = "四川省作家协会会员，番茄小说签约玄幻作家，拥有千万字长篇创作经验，深耕东方玄幻题材。",
                works = listOf("灵墟：剑棺，瞎剑客"),
                year = 2026,
                reason = "2026 年新晋金番作家。代表作《灵墟：剑棺，瞎剑客》为番茄小说巅峰榜作品，累计阅读量超千万，已出版实体书并改编漫剧《山海藏墟》。",
            ),
            RankingAuthor(
                name = "阿刀",
                badge = "番茄金番作家",
                title = "金番作家",
                bio = "番茄小说金番作家，擅长历史与家国叙事。",
                works = listOf("少年行", "山河志"),
            ),
            RankingAuthor(
                name = "爱哭的小十七",
                badge = "番茄金番作家",
                title = "金番作家 · 玄幻",
                bio = "番茄小说金番作家，代表作《万古第一废材》。",
                works = listOf("万古第一废材"),
            ),
            RankingAuthor(
                name = "80年代的风",
                badge = "番茄金番作家",
                title = "金番作家 · 历史",
                bio = "番茄小说金番作家，代表作《废物皇子：为何要逼我做皇帝？》。",
                works = listOf("废物皇子：为何要逼我做皇帝？"),
            ),
            RankingAuthor(
                name = "板面王仔",
                badge = "番茄金番作家",
                title = "2024 金番 · 历史古代实力作家",
                bio = "番茄小说金番作家，历史古代实力作家。",
                works = listOf("皇家金牌县令"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《皇家金牌县令》连续 7 个月霸榜番茄巅峰榜，长剧已售出。",
            ),
            RankingAuthor(
                name = "初点点",
                badge = "番茄金番作家",
                title = "金番作家 · 古言",
                bio = "番茄小说金番作家，擅长古代言情。",
                works = listOf("绮靡", "嫡女锦杀"),
            ),
            RankingAuthor(
                name = "采薇采薇",
                badge = "番茄金番作家",
                title = "金番作家 · 古言",
                bio = "番茄小说金番作家，代表作《穿成恶女后每天都在洗白》。",
                works = listOf("穿成恶女后每天都在洗白"),
            ),
            RankingAuthor(
                name = "丛月",
                badge = "番茄金番作家",
                title = "金番作家 · 古言",
                bio = "番茄小说金番作家，代表作《首辅家的锦鲤妻》。",
                works = listOf("首辅家的锦鲤妻"),
            ),
            RankingAuthor(
                name = "东周公子南",
                badge = "番茄金番作家",
                title = "金番作家 · 历史",
                bio = "番茄小说金番作家，代表作《冒姓琅琊》长期位居巅峰榜前列。",
                works = listOf("冒姓琅琊"),
            ),
            RankingAuthor(
                name = "恩怨各一半",
                badge = "番茄金番作家",
                title = "金番作家 · 都市年代",
                bio = "番茄小说金番作家，擅长年代与都市重生题材。",
                works = listOf("重生：回到1983当富翁"),
            ),
            RankingAuthor(
                name = "房车齐全",
                badge = "番茄金番作家",
                title = "2024 金番 · 年代文",
                bio = "番茄小说金番作家，擅长现实题材创作。",
                works = listOf("1987：今夜不眠"),
                year = 2024,
                reason = "2024 年度金番作家。都市年代力作《1987：今夜不眠》稳居单品类数据前列。",
            ),
            RankingAuthor(
                name = "冯一病",
                badge = "番茄金番作家",
                title = "金番作家 · 都市",
                bio = "番茄小说金番作家，代表作《都市：修仙十年，下山即无敌》。",
                works = listOf("都市：修仙十年，下山即无敌"),
            ),
            RankingAuthor(
                name = "枫舟问禅",
                badge = "番茄金番作家",
                title = "金番作家 · 仙侠",
                bio = "番茄小说金番作家，代表作《问鼎仙途》。",
                works = listOf("问鼎仙途"),
            ),
            RankingAuthor(
                name = "公主不回家",
                badge = "番茄金番作家",
                title = "2024 金番 · 00 后新锐作家",
                bio = "00 后新锐作家，擅长爆笑修仙日常。",
                works = listOf("一剑星河渡"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《一剑星河渡》为爆笑修仙日常，超 21 万人打出 9.6 高分。",
            ),
            RankingAuthor(
                name = "霍北山",
                badge = "番茄金番作家",
                title = "2024 金番 · 年代文爆款作家",
                bio = "番茄小说金番作家，年代文爆款作家。",
                works = listOf("昨日思念如风"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《昨日思念如风》改编短剧霸屏春节档。",
            ),
            RankingAuthor(
                name = "撼动猩",
                badge = "番茄金番作家",
                title = "2024 金番 · 游戏竞技",
                bio = "番茄小说金番作家，擅长反套路技术流游戏文。",
                works = listOf("网游：我有超神级天赋"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《网游：我有超神级天赋》累计读者已超千万。",
            ),
            RankingAuthor(
                name = "京祺",
                badge = "番茄金番作家",
                title = "金番作家 · 超人气婚恋言情作家",
                bio = "番茄小说金番作家，超人气婚恋言情作家，创作多部热销作品。",
                works = listOf("野玫瑰", "我于深渊时见你"),
            ),
            RankingAuthor(
                name = "君天",
                badge = "番茄金番作家",
                title = "金番作家",
                bio = "番茄小说金番作家，代表作《赘婿复仇，麒麟上身，我无敌了！》。",
                works = listOf("赘婿复仇，麒麟上身，我无敌了！"),
            ),
            RankingAuthor(
                name = "家养了只肥兔",
                badge = "番茄金番作家",
                title = "2024 金番 · 玄幻",
                bio = "番茄小说金番作家，擅长腹黑反派整活日常。",
                works = listOf("风起荒古"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《风起荒古》累计 500 万人加入书架阅读。",
            ),
            RankingAuthor(
                name = "洛宝儿",
                badge = "番茄金番作家",
                title = "金番作家",
                bio = "番茄小说金番作家，代表作《玫瑰锋芒》。",
                works = listOf("玫瑰锋芒"),
            ),
            RankingAuthor(
                name = "六个葫芦",
                badge = "番茄金番作家",
                title = "2024 金番 · 95 后作家",
                bio = "95 后作家，番茄小说金番作家，创作爆发力突出。",
                works = listOf("至死方休！", "时停起手"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《至死方休！》11 万人打出 9.6 高分；新作《时停起手》登顶年度巅峰榜，作品已实现动漫、纸质书、短剧多维度改编。",
            ),
            RankingAuthor(
                name = "梨花满园",
                badge = "番茄金番作家",
                title = "2024 金番 · 言情",
                bio = "番茄小说金番作家，代表作《光自冬日来》蝉联各言情阅读追更榜。",
                works = listOf("光自冬日来"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《光自冬日来》蝉联各言情阅读追更榜，斩获数十枚勋章。",
            ),
            RankingAuthor(
                name = "猫不秃",
                badge = "番茄金番作家",
                title = "金番作家",
                bio = "番茄小说金番作家，代表作《游戏入侵》。",
                works = listOf("游戏入侵"),
            ),
            RankingAuthor(
                name = "喵金金",
                badge = "番茄金番作家",
                title = "2024 金番 · 穿越爽文",
                bio = "番茄小说金番作家，擅长不落俗套的穿越爽文。",
                works = listOf("曦曦御心"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《曦曦御心》超百万在读。",
            ),
            RankingAuthor(
                name = "沐潇三生",
                badge = "番茄金番作家",
                title = "2024 金番 · 90 后 · 传统玄幻",
                bio = "90 后作家，番茄小说金番作家，深耕传统玄幻赛道，创作风格成熟。",
                works = listOf("天渊"),
                year = 2024,
                reason = "2024 年度金番作家、2025 年度中国网络文学影响力榜新人榜上榜作家。代表作《天渊》站内在读人数超 170 万，读者评分 9.5，长期稳居玄幻赛道榜首，动画改编已启动。",
            ),
            RankingAuthor(
                name = "鸟松米",
                badge = "番茄金番作家",
                title = "金番作家 · 言情",
                bio = "番茄小说金番作家，擅长细腻温暖的双向治愈爱情故事。",
                works = listOf("深情诱引", "过分野", "盛夏芬德拉"),
            ),
            RankingAuthor(
                name = "晴天白鹭",
                badge = "番茄金番作家",
                title = "2024 金番 · 女频人气作家",
                bio = "番茄小说金番作家，女频人气作家。",
                works = listOf("另谋高嫁：这侯府夫人我不做了！"),
                year = 2024,
                reason = "2024 年度金番作家。代表作《另谋高嫁：这侯府夫人我不做了！》为女频人气作品。",
            ),
            RankingAuthor(
                name = "宋象白",
                badge = "番茄金番作家",
                title = "2024 金番 · 古言",
                bio = "番茄小说金番作家，擅长古言题材。",
                works = listOf("十恶不赦", "野心不大，你和天下"),
                year = 2024,
                reason = "2024 年度金番作家。多部古言作品达 9.7 高分。",
            ),
            RankingAuthor(
                name = "小盐子",
                badge = "番茄金番作家",
                title = "金番作家 · 言情",
                bio = "番茄小说金番作家，擅长反套路言情。",
                works = listOf("蓄意逐风"),
                reason = "代表作《蓄意逐风》入选 2025 年度中国网络文学影响力榜网络小说榜，站内最高在读超 380 万，读者评分 9.8。",
            ),
            RankingAuthor(
                name = "妖夜",
                badge = "番茄金番作家",
                title = "金番作家 · 玄幻",
                bio = "番茄小说金番作家，擅长热血玄幻。",
                works = listOf("武碎星河"),
                reason = "代表作《武碎星河》入选 2025 年度中国网络文学影响力榜网络小说榜，百亿级点击量。",
            ),
        ),
    )
}
