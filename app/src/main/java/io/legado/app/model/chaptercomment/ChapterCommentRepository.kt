package io.legado.app.model.chaptercomment

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookHelp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 本章说（段评 / 章评）抓取。
 *
 * 目前接入：起点（m.qidian.com 的 reviewsummary4m / reviewlist4m，匿名可读，VIP 章同样可读）、
 * 番茄（App 端 commentapi idea/list + comment/list，匿名设备注册 + 签名，见 FanqieReadingApi）、
 * 七猫（wtzw.com 段落气泡 p = md5(段落正文).take(8)，匿名可读）、
 * 书旗（shuqi ocean h5 网关，段评按段落 orderId 0 起对齐，含付费章段评，见 QimaoShuqiApi）、
 * 飞卢（p.faloo.com 书评区，只有整本书评没有章/段评，书源书直接拉全书书评进整章弹层）。
 * 本地同名书：按书名 + 作者在站点搜书页找 bookId，再按章节名匹配目录，段落评论按段落序号 / 段落文本对齐。
 * 七猫 / 书旗是免费站，收录了大量起点收费小说，可替代起点 VIP 章节的本章说。
 */
object ChapterCommentRepository {

    data class CommentItem(
        val id: String,
        val paragraphIndex: Int,
        val nickName: String,
        val avatar: String,
        val content: String,
        val likeCount: Int,
        val time: String,
        val quoteContent: String,
        /** 书友配图 / 表情包图片（起点 imageDetail，退回 imagePre） */
        val imageUrl: String = "",
        /** 楼中楼回复总数（起点 rootReviewReplyCount，含 replies 预览） */
        val replyCount: Int = 0,
        /** 楼中楼回复预览（起点 reviewlist4m.replyList 默认只给前 2 条；展开全部后由 loadReplies 换成全量） */
        val replies: List<CommentItem> = emptyList(),
        /** 楼中楼回复对象昵称（"回复 @xx"）；主楼为空 */
        val replyToName: String = "",
    )

    /** 楼中楼一页（起点 quotereviewlist）。 */
    data class ReplyPage(
        val ok: Boolean,
        val page: Int = 1,
        val total: Int = 0,
        val isEnd: Boolean = true,
        val items: List<CommentItem> = emptyList(),
        val message: String = "",
    )

    /** 起点表情 [fn=N]（1..64）对应的图片地址；UI 渲染内联表情用。 */
    fun qidianEmojiUrl(faceId: Int): String? =
        if (faceId in 1..64) "https://qdfepccdn.qidian.com/gtimg/app_emoji_new/newface_$faceId.png" else null

    data class ParagraphGroup(
        val paragraphIndex: Int,
        val count: Int,
        val comments: List<CommentItem>,
    )

    data class Result(
        val ok: Boolean,
        val site: String = "",
        val message: String = "",
        val total: Int = 0,
        /** 本次实际拉到的评论条数（与 total 口径不同：total 与气泡同源，loaded 是已加载）。 */
        val loaded: Int = 0,
        val groups: List<ParagraphGroup> = emptyList(),
        val images: List<String> = emptyList(),
        val qidianBookId: String = "",
        val chapterTitle: String = "",
        val localBook: Boolean = false,
        val paragraphs: List<String> = emptyList(),
    )

    private data class CacheEntry(val at: Long, val result: Result)

    private const val CACHE_TTL_MS = 10 * 60 * 1000L
    private const val CACHE_MAX = 40
    private const val UA_MOBILE =
        "Mozilla/5.0 (Linux; Android 14; 23116PN5BC) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private const val UA_DESKTOP =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    /** 飞卢书评最多翻页数（防超长书评区无限翻页） */
    private const val MAX_FEILU_PAGES = 8
    private val PAGE_CONTEXT =
        Regex("""vite-plugin-ssr_pageContext"\s+type="application/json">([\s\S]*?)</script>""")
    private val DATE_FORMAT = SimpleDateFormat("MM-dd", Locale.CHINA)

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    /**
     * 段评气泡落点：起点段评序号（paragraphId，1 起，与 splitParagraphs 段落一一对应）+ 评论数。
     * 用归一化段落文本当 key，比用序号可靠——本地 EPUB 缓存正文带章节标题行、
     * 阅读器 ContentProcessor 又会去掉标题/重分段，两边序号会差好几位。
     */
    data class ParagraphCommentStat(val paragraphId: Int, val count: Int)

    /** 段落归一化 key：去掉所有空白（含全角空格/换行），只用于匹配同一段。 */
    fun paragraphKey(text: String): String {
        if (text.isEmpty()) return ""
        val sb = StringBuilder(text.length)
        for (c in text) {
            if (!c.isWhitespace()) sb.append(c)
        }
        return sb.toString()
    }

    private val countsCache = ConcurrentHashMap<String, Pair<Long, Map<String, ParagraphCommentStat>>>()
    private val bookIdCache = ConcurrentHashMap<String, String>()
    private val alignCache = ConcurrentHashMap<String, Map<Int, Pair<String, String>>>()
    private val fanqieBookIdCache = ConcurrentHashMap<String, String>()
    private val fanqieAlignCache = ConcurrentHashMap<String, Map<Int, Pair<String, String>>>()
    private val fanqieMissCache = ConcurrentHashMap<String, Long>()
    private val qmBookIdCache = ConcurrentHashMap<String, String>()
    private val qmBookMissCache = ConcurrentHashMap<String, Long>()
    private val qmChapterCache = ConcurrentHashMap<String, List<QimaoShuqiApi.Chapter>>()
    private val qmAlignCache = ConcurrentHashMap<String, Map<Int, Pair<String, String>>>()
    private val sqBookIdCache = ConcurrentHashMap<String, String>()
    private val sqBookMissCache = ConcurrentHashMap<String, Long>()
    private val sqChapterCache = ConcurrentHashMap<String, List<QimaoShuqiApi.Chapter>>()
    private val sqAlignCache = ConcurrentHashMap<String, Map<Int, Pair<String, String>>>()
    private val sqParaCache = ConcurrentHashMap<String, List<QimaoShuqiApi.Paragraph>>()
    private val cwBookIdCache = ConcurrentHashMap<String, String>()
    private val cwBookMissCache = ConcurrentHashMap<String, Long>()
    private val cwAlignCache = ConcurrentHashMap<String, Map<Int, Pair<String, String>>>()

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
        fun put(url: HttpUrl, cookie: Cookie) {
            val list = store.getOrPut(url.host) { mutableListOf() }
            list.removeAll { it.name == cookie.name }
            list.add(cookie)
        }
    }

    private val client = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** 诊断日志（tag WBCC，仅调试定位用）。 */
    private fun wbcc(msg: String) {
        runCatching { android.util.Log.d("WBCC", msg) }
    }

    /**
     * 按章节索引加载本章说（供 UI 调用，DAO / 正文读取都收在数据层，避免 UI 直连数据库）。
     */
    suspend fun loadAt(book: Book, chapterIndex: Int): Result = withContext(Dispatchers.IO) {
        val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, chapterIndex)
            ?: return@withContext Result(ok = false, message = "未找到当前章节")
        val content = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
        load(book, chapter, content)
    }

    suspend fun load(book: Book, chapter: BookChapter, chapterContent: String?): Result =
        withContext(Dispatchers.IO) {
            val key = "${book.bookUrl}|${chapter.index}"
            val cached = cache[key]
            if (cached != null && System.currentTimeMillis() - cached.at < CACHE_TTL_MS) {
                return@withContext cached.result
            }
            val paragraphs = splitParagraphs(chapterContent)
            val result = runCatching { fetch(book, chapter, chapterContent) }
                .getOrElse { e ->
                    wbcc("load err: ${e.localizedMessage}")
                    Result(ok = false, message = "本章说获取失败：${e.localizedMessage ?: "网络异常"}")
                }
                .let { r ->
                    // 番茄/七猫/书旗的 paragraphId 按「不含首行标题」的正文段编号，其 paragraphs 已给出不含标题的正文段；
                    // 起点沿用含标题的 splitParagraphs。仅当结果未带 paragraphs 时用含标题的段落表补（避免整章面板引文错位一段）。
                    if (r.paragraphs.isEmpty()) r.copy(paragraphs = paragraphs) else r
                }
            wbcc("load ${book.name}|${chapter.index} ok=${result.ok} site=${result.site} total=${result.total} groups=${result.groups.size} msg=${result.message}")
            if (cache.size >= CACHE_MAX) {
                val oldest = cache.entries.minByOrNull { it.value.at }?.key
                if (oldest != null) cache.remove(oldest)
            }
            cache[key] = CacheEntry(System.currentTimeMillis(), result)
            result
        }

    /** 起点 bookId + chapterId + 是否本地书匹配所得。 */
    private data class Target(val bookId: String, val chapterId: String, val local: Boolean)

    /** 仅供阅读页同步取缓存（整书分页循环里不能联网）。 */
    fun cachedCounts(bookUrl: String, chapterIndex: Int): Map<String, ParagraphCommentStat> {
        val cached = countsCache["$bookUrl|$chapterIndex"] ?: return emptyMap()
        if (System.currentTimeMillis() - cached.first >= CACHE_TTL_MS) return emptyMap()
        return cached.second
    }

    /**
     * 本章各段评论（归一化段落文本 → 段评序号 + 数量，仅 pid > 0 的段评；章评 -1 不进正文气泡）。
     * 供阅读页在段落末尾画「本章说」气泡。未支持的书源 / 未匹配的本地书返回空表。
     * 段评序号取自 chapterContent 按 splitParagraphs 切分的 1-based 序号（起点 paragraphId 与其一致），
     * 点击弹窗时用 record 里的 paragraphId 拉 reviewlist 和原文引用。
     */
    suspend fun counts(book: Book, chapter: BookChapter): Map<String, ParagraphCommentStat> =
        withContext(Dispatchers.IO) {
            val key = "${book.bookUrl}|${chapter.index}"
            val cached = countsCache[key]
            if (cached != null && System.currentTimeMillis() - cached.first < CACHE_TTL_MS) {
                return@withContext cached.second
            }
            val result: Map<String, ParagraphCommentStat> = try {
                val target = resolveTarget(book, chapter)
                wbcc("counts start ${book.name}|${chapter.index} target=${target?.bookId}/${target?.chapterId}")
                // 起点有数据优先用起点；起点未命中 / 返回空（收费章匿名受限、接口失败等）→ 番茄 → 七猫 → 书旗
                val qRes = if (target != null) runCatching { qidianStatMap(target, book, chapter) } else null
                val qidianMap = qRes?.getOrNull().orEmpty()
                if (qidianMap.isNotEmpty()) {
                    wbcc("counts qidian=${qidianMap.size}")
                    qidianMap
                } else {
                    val altMap = alternativeStatMap(book, chapter)
                    wbcc("counts alt=${altMap.size} qidianErr=${qRes?.exceptionOrNull()?.localizedMessage}")
                    // 起点本身异常且替代源也没有数据：不落缓存，下次进入还能重试
                    if (altMap.isEmpty() && qRes?.isFailure == true) throw qRes.exceptionOrNull()!!
                    altMap
                }
            } catch (e: Exception) {
                wbcc("counts err: ${e.localizedMessage} @ ${e.stackTrace.firstOrNull()}")
                // 网络/解析异常不落缓存：下次进入该章还能重试，不能把一次失败钉死 10 分钟无气泡。
                return@withContext emptyMap()
            }
            if (countsCache.size >= CACHE_MAX) {
                countsCache.entries.minByOrNull { it.value.first }?.let { countsCache.remove(it.key) }
            }
            countsCache[key] = System.currentTimeMillis() to result
            result
        }

    /** 起点段评气泡表（reviewsummary4m 的段落 textCount/reviewNum）。接口无数据或未开启返回空表。 */
    private fun qidianStatMap(
        target: Target,
        book: Book,
        chapter: BookChapter,
    ): Map<String, ParagraphCommentStat> {
        val data = qidianSummary(target) ?: return emptyMap()
        if (data.int("enableReview") == 0) return emptyMap()
        val content = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
        val paragraphs = splitParagraphs(content)
        val keys = paragraphs.map { paragraphKey(it) }
        val dup = HashMap<String, Int>()
        keys.forEach { k -> if (k.isNotEmpty()) dup[k] = (dup[k] ?: 0) + 1 }
        val map = HashMap<String, ParagraphCommentStat>()
        data.arr("list").forEach { el ->
            if (!el.isJsonObject) return@forEach
            val o = el.asJsonObject
            val pid = o.int("paragraphId")
            val count = o.int("textCount").let { if (it > 0) it else o.int("reviewNum") }
            if (pid > 0 && count > 0) {
                val pk = keys.getOrNull(pid - 1).orEmpty()
                // 同一章里文本完全相同的段落无法确定是哪一段，宁可不显示也不能张冠李戴。
                if (pk.isNotEmpty() && dup[pk] == 1) {
                    map[pk] = ParagraphCommentStat(pid, count)
                }
            }
        }
        return map
    }

    /** 替代来源的气泡表：刺猬猫书优先刺猬猫；否则 番茄 → 七猫 → 书旗 → 刺猬猫（仅配置了令牌时）。 */
    private fun alternativeStatMap(book: Book, chapter: BookChapter): Map<String, ParagraphCommentStat> {
        val content = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
        val body = fanqieBodyParagraphs(chapter, splitParagraphs(content))
        wbcc("altMap body=${body.size}")
        if (isCiweimaoBook(book)) {
            val cwFirst = runCatching { resolveCiweimaoTarget(book, chapter) }.getOrNull()
            if (cwFirst != null) {
                val mRes = runCatching { ciweimaoStatMap(cwFirst, body) }
                wbcc("altMap cwFirst=${cwFirst.bookId}/${cwFirst.chapterId} map=${mRes.getOrNull()?.size} err=${mRes.exceptionOrNull()?.localizedMessage}")
                val m = mRes.getOrDefault(emptyMap())
                if (m.isNotEmpty()) return m
            }
        }
        val fq = runCatching { resolveFanqieTarget(book, chapter) }.onFailure { wbcc("altMap fq resolve err=${it.localizedMessage}") }.getOrNull()
        wbcc("altMap fq=${fq?.bookId}/${fq?.chapterId}")
        if (fq != null) {
            val statsRes = runCatching { FanqieReadingApi.commentStats(fq.chapterId) }
            wbcc("altMap fq stats=${statsRes.getOrNull()?.size} err=${statsRes.exceptionOrNull()?.localizedMessage}")
            val stats = statsRes.getOrDefault(emptyMap())
            if (stats.isNotEmpty()) return fanqieStatMap(stats, body)
        }
        val qm = runCatching { resolveQimaoTarget(book, chapter) }.onFailure { wbcc("altMap qm resolve err=${it.localizedMessage}") }.getOrNull()
        wbcc("altMap qm=${qm?.bookId}/${qm?.chapterId}/${qm?.chapterMd5?.take(8)}")
        if (qm != null) {
            val mRes = runCatching { qimaoStatMap(qm, body) }
            wbcc("altMap qm map=${mRes.getOrNull()?.size} err=${mRes.exceptionOrNull()?.localizedMessage}")
            val m = mRes.getOrDefault(emptyMap())
            if (m.isNotEmpty()) return m
        }
        val sq = runCatching { resolveShuqiTarget(book, chapter) }.onFailure { wbcc("altMap sq resolve err=${it.localizedMessage}") }.getOrNull()
        wbcc("altMap sq=${sq?.bookId}/${sq?.chapterId}")
        if (sq != null) {
            val mRes = runCatching { shuqiStatMap(sq, body) }
            wbcc("altMap sq map=${mRes.getOrNull()?.size} err=${mRes.exceptionOrNull()?.localizedMessage}")
            val m = mRes.getOrDefault(emptyMap())
            if (m.isNotEmpty()) return m
        }
        val cw = runCatching { resolveCiweimaoTarget(book, chapter) }.onFailure { wbcc("altMap cw resolve err=${it.localizedMessage}") }.getOrNull()
        wbcc("altMap cw=${cw?.bookId}/${cw?.chapterId}")
        if (cw != null) {
            val mRes = runCatching { ciweimaoStatMap(cw, body) }
            wbcc("altMap cw map=${mRes.getOrNull()?.size} err=${mRes.exceptionOrNull()?.localizedMessage}")
            return mRes.getOrDefault(emptyMap())
        }
        return emptyMap()
    }

    /** 替代来源的单段本章说：刺猬猫书优先刺猬猫，否则 番茄 → 七猫 → 书旗 → 刺猬猫；取第一个有评论的源，全空返回首个可用结果，全未匹配返回 null。 */
    private fun alternativeParagraph(
        book: Book,
        chapter: BookChapter,
        paragraphIndex: Int,
        paragraphs: List<String>,
    ): Result? {
        val body = fanqieBodyParagraphs(chapter, paragraphs)
        var firstOk: Result? = null
        var firstAny: Result? = null
        fun consider(r: Result?): Result? {
            if (r == null) return null
            if (r.ok && r.groups.isNotEmpty()) return r
            if (r.ok && firstOk == null) firstOk = r
            if (firstAny == null) firstAny = r
            return null
        }
        if (isCiweimaoBook(book)) {
            val cw0 = runCatching { resolveCiweimaoTarget(book, chapter) }.getOrNull()
            if (cw0 != null) {
                consider(runCatching { loadCiweimaoParagraph(cw0, chapter, paragraphIndex, body) }.getOrNull())?.let { return it }
            }
        }
        val fq = resolveFanqieTarget(book, chapter)
        if (fq != null) {
            consider(runCatching { loadFanqieParagraph(fq, chapter, paragraphIndex, body) }.getOrNull())?.let { return it }
        }
        val qm = resolveQimaoTarget(book, chapter)
        if (qm != null) {
            consider(runCatching { loadQimaoParagraph(qm, chapter, paragraphIndex, body) }.getOrNull())?.let { return it }
        }
        val sq = resolveShuqiTarget(book, chapter)
        if (sq != null) {
            consider(runCatching { loadShuqiParagraph(sq, chapter, paragraphIndex, body) }.getOrNull())?.let { return it }
        }
        val cw = resolveCiweimaoTarget(book, chapter)
        if (cw != null) {
            consider(runCatching { loadCiweimaoParagraph(cw, chapter, paragraphIndex, body) }.getOrNull())?.let { return it }
        }
        return firstOk ?: firstAny
    }

    /** 单段本章说（阅读页点段落末尾气泡弹窗用）：返回该段评论列表与段落引用。 */
    suspend fun loadParagraphAt(
        book: Book,
        chapterIndex: Int,
        paragraphIndex: Int,
    ): Result = withContext(Dispatchers.IO) {
        val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, chapterIndex)
            ?: return@withContext Result(ok = false, message = "未找到当前章节")
        val content = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
        val paragraphs = splitParagraphs(content)
        val localBook = !book.bookUrl.startsWith("http", ignoreCase = true)
        try {
            val target = resolveTarget(book, chapter)
            if (target == null) {
                val alt = runCatching {
                    alternativeParagraph(book, chapter, paragraphIndex, paragraphs)
                }.getOrNull()
                if (alt != null) return@withContext alt
                return@withContext Result(
                    ok = false,
                    site = "",
                    message = if (localBook) "本地书未在起点/番茄/七猫/书旗/刺猬猫找到同名同作者的作品"
                    else "当前书源暂不支持本章说（已支持：起点、番茄、七猫、书旗、刺猬猫、飞卢书评）",
                    localBook = localBook,
                    paragraphs = paragraphs,
                )
            }
            val data = qidianSummary(target)
            if (data == null || data.int("enableReview") == 0) {
                val alt = runCatching {
                    alternativeParagraph(book, chapter, paragraphIndex, paragraphs)
                }.getOrNull()
                if (alt != null && alt.ok) return@withContext alt
                return@withContext Result(
                    ok = false, site = "起点",
                    message = if (data == null) "起点本章说接口无数据" else "本章未开启本章说",
                    qidianBookId = target.bookId, localBook = target.local, paragraphs = paragraphs,
                )
            }
            val csrf = ensureQidianCsrf(target.bookId)
            val referer = "https://m.qidian.com/chapter/${target.bookId}/${target.chapterId}/"
            // 与段末气泡同源：气泡数字取自 reviewsummary4m 的 textCount/reviewNum
            val summaryCount = data.arr("list").firstOrNull { el ->
                el.isJsonObject && el.asJsonObject.int("paragraphId") == paragraphIndex
            }?.asJsonObject?.let { o ->
                o.int("textCount").let { c -> if (c > 0) c else o.int("reviewNum") }
            } ?: 0
            val comments = mutableListOf<CommentItem>()
            for (page in 1..10) {
                val url = "https://m.qidian.com/webcommon/chapterreview/reviewlist4m" +
                    "?bookId=${target.bookId}&chapterId=${target.chapterId}" +
                    "&paragraphId=$paragraphIndex&page=$page&_csrfToken=$csrf"
                val json = runCatching { getQidianJson(url, referer) }.getOrNull() ?: break
                val d = json.obj("data") ?: break
                val list = d.arr("list")
                list.forEach { el ->
                    if (!el.isJsonObject) return@forEach
                    parseQidianComment(el.asJsonObject, paragraphIndex)?.let { comments += it }
                }
                val isEnd = d.get("isEnd")?.let { el ->
                    runCatching { el.asInt == 1 || el.asBoolean }.getOrDefault(false)
                } ?: false
                if (isEnd || list.size() == 0) break
            }
            // 起点本段没有评论（收费章匿名限制等）→ 尝试番茄 / 七猫 / 书旗
            if (comments.isEmpty()) {
                val alt = runCatching {
                    alternativeParagraph(book, chapter, paragraphIndex, paragraphs)
                }.getOrNull()
                if (alt != null && alt.ok) return@withContext alt
            }
            val groups = if (comments.isEmpty()) emptyList() else listOf(
                ParagraphGroup(paragraphIndex, comments.size, comments)
            )
            Result(
                ok = comments.isNotEmpty(),
                site = "起点",
                message = if (comments.isEmpty()) "该段暂无书友评论" else "",
                total = if (summaryCount > 0) summaryCount else comments.size,
                loaded = comments.size,
                groups = groups,
                qidianBookId = target.bookId,
                chapterTitle = chapter.title,
                localBook = target.local,
                paragraphs = paragraphs,
            )
        } catch (e: Exception) {
            val alt = runCatching {
                alternativeParagraph(book, chapter, paragraphIndex, paragraphs)
            }.getOrNull()
            if (alt != null && alt.ok) return@withContext alt
            Result(
                ok = false, site = "起点",
                message = "本章说获取失败：${e.localizedMessage ?: "网络异常"}",
                paragraphs = paragraphs, localBook = localBook,
            )
        }
    }

    /**
     * 起点楼中楼：点「查看全部 N 条回复」时按需拉某条主评论的全部回复。
     * 接口 webcommon/chapterreview/quotereviewlist（每页 10 条，isEnd=1 结束）。
     */
    suspend fun loadReplies(
        book: Book,
        chapterIndex: Int,
        reviewId: String,
        page: Int = 1,
        site: String = "",
    ): ReplyPage = withContext(Dispatchers.IO) {
        if (reviewId.isBlank()) {
            return@withContext ReplyPage(ok = false, page = page, isEnd = true, message = "评论 ID 为空")
        }
        if (site == "番茄") {
            return@withContext loadFanqieReplies(book, chapterIndex, reviewId, page)
        }
        if (site == "刺猬猫") {
            return@withContext loadCiweimaoReplies(book, chapterIndex, reviewId, page)
        }
        val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, chapterIndex)
            ?: return@withContext ReplyPage(ok = false, page = page, isEnd = true, message = "未找到当前章节")
        val target = runCatching { resolveTarget(book, chapter) }.getOrNull()
            ?: return@withContext ReplyPage(ok = false, page = page, isEnd = true, message = "未匹配到起点同名书")
        runCatching {
            val csrf = ensureQidianCsrf(target.bookId)
            val referer = "https://m.qidian.com/chapter/${target.bookId}/${target.chapterId}/"
            val url = "https://m.qidian.com/webcommon/chapterreview/quotereviewlist" +
                "?bookId=${target.bookId}&chapterId=${target.chapterId}" +
                "&reviewId=${URLEncoder.encode(reviewId, "UTF-8")}&page=$page&_csrfToken=$csrf"
            val json = getQidianJson(url, referer)
            val d = json.obj("data") ?: error("起点回复接口无数据")
            val items = d.arr("list").mapNotNull { el ->
                if (el.isJsonObject) parseQidianComment(el.asJsonObject, 0, isReply = true) else null
            }
            val isEnd = d.get("isEnd")?.let { el ->
                runCatching { el.asInt == 1 || el.asBoolean }.getOrDefault(false)
            } ?: items.isEmpty()
            val total = d.int("total").let { if (it > 0) it else items.size }
            ReplyPage(ok = true, page = page, total = total, isEnd = isEnd || items.isEmpty(), items = items)
        }.getOrElse { e ->
            wbcc("loadReplies err: ${e.localizedMessage}")
            ReplyPage(ok = false, page = page, isEnd = true, message = e.localizedMessage ?: "回复获取失败")
        }
    }

    /** 番茄楼中楼游标：commentId → 下一页 cursor（UI 按 page=1,2,3… 顺序拉）。 */
    private val fanqieReplyCursor = ConcurrentHashMap<String, String>()

    /**
     * 番茄楼中楼：点「查看全部 N 条回复」时按需拉 reply/list（comment_source=5，cursor 翻页）。
     * comment/list 不内嵌回复，第一页从空 cursor 起；每页把下一页 cursor 记在 fanqieReplyCursor。
     */
    private fun loadFanqieReplies(book: Book, chapterIndex: Int, commentId: String, page: Int): ReplyPage {
        val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, chapterIndex)
            ?: return ReplyPage(ok = false, page = page, isEnd = true, message = "未找到当前章节")
        runCatching { resolveFanqieTarget(book, chapter) }.getOrNull()
            ?: return ReplyPage(ok = false, page = page, isEnd = true, message = "未匹配到番茄同名书")
        return runCatching {
            val cursor = if (page <= 1) {
                fanqieReplyCursor.remove(commentId).orEmpty()
            } else {
                fanqieReplyCursor[commentId]
                    ?: return@runCatching ReplyPage(ok = true, page = page, isEnd = true)
            }
            val rp = FanqieReadingApi.commentReplies(commentId, cursor)
            if (!rp.ok) {
                return@runCatching ReplyPage(
                    ok = false, page = page, isEnd = true,
                    message = rp.message.ifBlank { "回复获取失败" },
                )
            }
            if (rp.hasMore && rp.cursor.isNotBlank() && rp.cursor != cursor) {
                fanqieReplyCursor[commentId] = rp.cursor
            } else {
                fanqieReplyCursor.remove(commentId)
            }
            val items = rp.replies.map { fanqieCommentItem(it, 0) }
            ReplyPage(
                ok = true,
                page = page,
                total = if (rp.total > 0) rp.total else items.size,
                isEnd = !rp.hasMore || items.isEmpty(),
                items = items,
            )
        }.getOrElse { e ->
            wbcc("loadFanqieReplies err: ${e.localizedMessage}")
            ReplyPage(ok = false, page = page, isEnd = true, message = e.localizedMessage ?: "回复获取失败")
        }
    }

    /**
     * 起点单条评论对象 → CommentItem：
     * - 保留 [fn=N] 表情标记（UI 渲染成内联小图，不认识的编号原样显示）；
     * - 配图 / 表情包图片取 imageDetail，退回 imagePre；
     * - 主楼解析 replyList（预览≤2条）+ rootReviewReplyCount（回复总数），回复自身无楼中楼。
     */
    private fun parseQidianComment(
        o: JsonObject,
        paragraphIndex: Int,
        isReply: Boolean = false,
    ): CommentItem? {
        val content = o.str("content").trim()
        val img = o.str("imageDetail").ifBlank { o.str("imagePre") }
            .let { if (it.startsWith("http", ignoreCase = true)) it else "" }
        if (content.isEmpty() && img.isEmpty()) return null
        val replies = if (isReply) emptyList() else o.arr("replyList").mapNotNull { el ->
            if (el.isJsonObject) parseQidianComment(el.asJsonObject, paragraphIndex, isReply = true) else null
        }
        val replyTotal = if (isReply) 0 else maxOf(o.int("rootReviewReplyCount"), replies.size)
        val quoteNick = o.str("quoteNickName").trim()
        return CommentItem(
            id = o.str("reviewId"),
            paragraphIndex = paragraphIndex,
            nickName = o.str("nickName").ifBlank { "书友" },
            avatar = o.str("avatar"),
            content = content,
            likeCount = o.int("likeCount"),
            time = formatQidianTime(o.str("createTime")),
            quoteContent = o.str("quoteContent"),
            imageUrl = img,
            replyCount = replyTotal,
            replies = replies,
            replyToName = if (isReply) quoteNick else "",
        )
    }

    /** 起点时间两种格式：reviewlist4m 是毫秒时间戳串，quotereviewlist 是 "yyyy-MM-dd HH:mm:ss"。 */
    private fun formatQidianTime(raw: String): String {
        if (raw.isBlank()) return ""
        raw.toLongOrNull()?.let { return formatTime(raw) }
        return Regex("""^\d{4}-(\d{2}-\d{2})[ T](\d{2}:\d{2})""").find(raw)
            ?.let { "${it.groupValues[1]} ${it.groupValues[2]}" } ?: raw
    }

    /** 解析书源对应的起点 bookId/chapterId（在线起点书 或 本地书匹配起点同名书）。 */
    private fun resolveTarget(book: Book, chapter: BookChapter): Target? {
        val onlineBookId = qidianBookIdFromUrl(book.bookUrl)
        if (onlineBookId != null) {
            val chapterId = qidianChapterIdFromUrl(chapter.url) ?: return null
            return Target(onlineBookId, chapterId, false)
        }
        if (!book.bookUrl.startsWith("http", ignoreCase = true)) {
            val matchedBookId = bookIdCache[book.bookUrl]
                ?: searchQidianBookId(book.name, book.author)?.also { bookIdCache[book.bookUrl] = it }
                ?: return null
            val alignKey = "${book.bookUrl}|$matchedBookId"
            val aligned = alignCache[alignKey]
                ?: alignLocalChapters(book, matchedBookId)?.also { alignCache[alignKey] = it }
            val chapterId = (aligned?.get(chapter.index) ?: matchQidianChapter(matchedBookId, chapter))?.first
                ?: return null
            return Target(matchedBookId, chapterId, true)
        }
        return null
    }

    /** 起点本章说汇总（各段评论数）；失败返回 null。 */
    private fun qidianSummary(target: Target): JsonObject? {
        val csrf = ensureQidianCsrf(target.bookId)
        val referer = "https://m.qidian.com/chapter/${target.bookId}/${target.chapterId}/"
        val url = "https://m.qidian.com/webcommon/chapterreview/reviewsummary4m" +
            "?bookId=${target.bookId}&chapterId=${target.chapterId}&_csrfToken=$csrf"
        val json = runCatching { getQidianJson(url, referer) }.getOrNull() ?: return null
        return json.obj("data")
    }

    private fun fetch(book: Book, chapter: BookChapter, chapterContent: String?): Result {
        // 飞卢书：网页只有整本书评（无章/段评），优先把全书书评接进整章弹层；书评为空时继续走通用链
        feiluBookIdFromUrl(book.bookUrl)?.let { bid ->
            val feilu = runCatching { fetchFeiluReviews(bid, book, chapter, chapterContent) }.getOrNull()
            if (feilu != null && feilu.ok) return feilu
        }
        val onlineBookId = qidianBookIdFromUrl(book.bookUrl)
        if (onlineBookId != null) {
            val chapterId = qidianChapterIdFromUrl(chapter.url)
                ?: return Result(ok = false, site = "起点", message = "无法识别起点章节 ID")
            val q = runCatching {
                fetchQidian(onlineBookId, chapterId, chapterContent, book, local = false, chapter = chapter)
            }.getOrNull()
            if (q != null && q.ok) return q
            val alt = runCatching {
                fetchAlternatives(book, chapter, chapterContent, local = false)
            }.getOrNull()
            if (alt != null) return alt
            return q ?: Result(ok = false, site = "起点", message = "起点本章说获取失败")
        }
        // 本地书：按书名 + 作者匹配起点同名书；起点目录 / 未匹配则依次回退 番茄 / 七猫 / 书旗
        if (!book.bookUrl.startsWith("http", ignoreCase = true)) {
            val matchedBookId = bookIdCache[book.bookUrl]
                ?: searchQidianBookId(book.name, book.author)?.also { bookIdCache[book.bookUrl] = it }
            if (matchedBookId != null) {
                val alignKey = "${book.bookUrl}|$matchedBookId"
                val aligned = alignCache[alignKey]
                    ?: alignLocalChapters(book, matchedBookId)?.also { alignCache[alignKey] = it }
                val matched = aligned?.get(chapter.index) ?: matchQidianChapter(matchedBookId, chapter)
                val chapterId = matched?.first
                wbcc("fetch local ${book.name} qidianBook=$matchedBookId aligned=${aligned?.size} chapterId=$chapterId")
                if (chapterId != null) {
                    val q = runCatching {
                        fetchQidian(matchedBookId, chapterId, chapterContent, book, local = true, chapter = chapter)
                    }.getOrNull()
                    wbcc("fetch local qidian res ok=${q?.ok} site=${q?.site} msg=${q?.message} total=${q?.total}")
                    if (q != null && q.ok) return q
                    // 起点有书但本章没有本章说（收费章匿名限制等）→ 换 番茄 / 七猫 / 书旗
                    val alt = runCatching {
                        fetchAlternatives(book, chapter, chapterContent, local = true)
                    }.getOrNull()
                    if (alt != null) return alt
                    return q ?: Result(
                        ok = false, site = "起点", message = "起点本章说获取失败",
                        qidianBookId = matchedBookId, localBook = true,
                    )
                }
                // 起点目录拿不到（匿名目录接口失效等）或未对齐 → 换 番茄 / 七猫 / 书旗
                val alt = runCatching {
                    fetchAlternatives(book, chapter, chapterContent, local = true)
                }.getOrNull()
                if (alt != null) return alt
                return Result(
                    ok = false,
                    site = "起点",
                    message = "起点目录中未匹配到本章（${chapter.title}）",
                    qidianBookId = matchedBookId,
                    localBook = true,
                )
            }
            val alt = runCatching {
                fetchAlternatives(book, chapter, chapterContent, local = true)
            }.getOrNull()
            if (alt != null) return alt
            return Result(
                ok = false,
                site = "",
                message = "本地书未在起点/番茄/七猫/书旗/刺猬猫找到同名同作者的作品，无法获取本章说",
                localBook = true,
            )
        }
        val alt = runCatching {
            fetchAlternatives(book, chapter, chapterContent, local = false)
        }.getOrNull()
        if (alt != null) return alt
        return Result(
            ok = false,
            message = "当前书源暂不支持本章说（已支持：起点、番茄、七猫、书旗、刺猬猫、飞卢书评）",
        )
    }

    /** 起点未匹配/无数据时的替代来源：刺猬猫书优先刺猬猫；否则 番茄 → 七猫 → 书旗 → 刺猬猫；取第一个真正拿到评论的源；全部未匹配返回 null。 */
    private fun fetchAlternatives(
        book: Book,
        chapter: BookChapter,
        chapterContent: String?,
        local: Boolean,
    ): Result? {
        var firstAny: Result? = null
        if (isCiweimaoBook(book)) {
            val cw0 = runCatching { resolveCiweimaoTarget(book, chapter) }.onFailure { wbcc("fetchAlt cw resolve err=${it.localizedMessage}") }.getOrNull()
            wbcc("fetchAlt cw=${cw0?.bookId}/${cw0?.chapterId}")
            if (cw0 != null) {
                val r = runCatching { fetchCiweimao(cw0, chapter, chapterContent, local) }.onFailure { wbcc("fetchAlt cw err=${it.localizedMessage}") }.getOrNull()
                wbcc("fetchAlt cw res ok=${r?.ok} total=${r?.total} msg=${r?.message}")
                if (r != null && r.ok) return r
                if (r != null) firstAny = r
            }
        }
        val fq = runCatching { resolveFanqieTarget(book, chapter) }.onFailure { wbcc("fetchAlt fq resolve err=${it.localizedMessage}") }.getOrNull()
        wbcc("fetchAlt fq=${fq?.bookId}/${fq?.chapterId}")
        if (fq != null) {
            val r = runCatching { fetchFanqie(fq, chapter, chapterContent, local) }.onFailure { wbcc("fetchAlt fq err=${it.localizedMessage}") }.getOrNull()
            wbcc("fetchAlt fq res ok=${r?.ok} total=${r?.total} msg=${r?.message}")
            if (r != null && r.ok) return r
            if (r != null) firstAny = r
        }
        val qm = runCatching { resolveQimaoTarget(book, chapter) }.onFailure { wbcc("fetchAlt qm resolve err=${it.localizedMessage}") }.getOrNull()
        wbcc("fetchAlt qm=${qm?.bookId}/${qm?.chapterId}")
        if (qm != null) {
            val r = runCatching { fetchQimao(qm, chapter, chapterContent) }.onFailure { wbcc("fetchAlt qm err=${it.localizedMessage}") }.getOrNull()
            wbcc("fetchAlt qm res ok=${r?.ok} total=${r?.total} msg=${r?.message}")
            if (r != null && r.ok) return r
            if (r != null && firstAny == null) firstAny = r
        }
        val sq = runCatching { resolveShuqiTarget(book, chapter) }.onFailure { wbcc("fetchAlt sq resolve err=${it.localizedMessage}") }.getOrNull()
        wbcc("fetchAlt sq=${sq?.bookId}/${sq?.chapterId}")
        if (sq != null) {
            val r = runCatching { fetchShuqi(sq, chapter, chapterContent) }.onFailure { wbcc("fetchAlt sq err=${it.localizedMessage}") }.getOrNull()
            wbcc("fetchAlt sq res ok=${r?.ok} total=${r?.total} msg=${r?.message}")
            if (r != null && r.ok) return r
            if (r != null && firstAny == null) firstAny = r
        }
        val cw = runCatching { resolveCiweimaoTarget(book, chapter) }.onFailure { wbcc("fetchAlt cw resolve err=${it.localizedMessage}") }.getOrNull()
        wbcc("fetchAlt cw=${cw?.bookId}/${cw?.chapterId}")
        if (cw != null) {
            val r = runCatching { fetchCiweimao(cw, chapter, chapterContent, local) }.onFailure { wbcc("fetchAlt cw err=${it.localizedMessage}") }.getOrNull()
            wbcc("fetchAlt cw res ok=${r?.ok} total=${r?.total} msg=${r?.message}")
            if (r != null && r.ok) return r
            if (r != null && firstAny == null) firstAny = r
        }
        return firstAny
    }

    // ---------------- 飞卢（p.faloo.com 书评区：只有整本书评，无章/段评） ----------------

    /** 飞卢全书书评弹层用的段落号（-1 是起点章评，-2 是飞卢全书书评）。 */
    private const val FEILU_BOOK_REVIEW_PID = -2

    private fun feiluBookIdFromUrl(url: String): String? {
        if (!url.contains("faloo.com", ignoreCase = true)) return null
        return Regex("""faloo\.com/(\d{4,})\.html""").find(url)?.groupValues?.get(1)
            ?: Regex("""faloo\.com/(\d{4,})(?:[?_/#]|$)""").find(url)?.groupValues?.get(1)
    }

    /**
     * 飞卢页面可能是 JS 下发 C3VK cookie 的挑战页（<2KB、含 document.cookie/window.open），写入 cookie 重试一次。
     * 用桌面 UA 抓：PC 页面带「共X页 Y条」总数与每页约 50 条（移动 UA 无总数文本且每页更少）；
     * 两种 UA 的 DOM（div.litem / c_CommentID / show_comment_content）一致。
     */
    private fun getFeiluHtml(url: String): String? {
        for (attempt in 0..1) {
            val text = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", UA_DESKTOP)
                    .header("Referer", "https://www.faloo.com/")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .build()
                client.newCall(req).execute().use { resp ->
                    val bytes = resp.body?.bytes() ?: return null
                    String(bytes, java.nio.charset.Charset.forName("GBK"))
                }
            }.getOrNull() ?: return null
            if (attempt == 0 && text.length < 2048 && text.contains("C3VK=") &&
                (text.contains("document.cookie") || text.contains("window.open"))
            ) {
                val token = Regex("C3VK=([0-9A-Za-z]{4,})").find(text)?.groupValues?.get(1)
                val httpUrl = url.toHttpUrlOrNull()
                if (!token.isNullOrBlank() && httpUrl != null) {
                    cookieJar.put(
                        httpUrl,
                        Cookie.Builder()
                            .name("C3VK").value(token)
                            .domain(httpUrl.host).path("/")
                            .expiresAt(System.currentTimeMillis() + 300_000L)
                            .build()
                    )
                    continue
                }
            }
            return text
        }
        return null
    }

    /** show_comment_content('...', id) 里的 JS 字符串还原成纯文本。 */
    private fun decodeFeiluComment(raw: String): String {
        var s = Regex("""\\u([0-9a-fA-F]{4})""").replace(raw) { m ->
            m.groupValues[1].toInt(16).toChar().toString()
        }
        s = s.replace("\\/", "/")
            .replace("\\'", "'")
            .replace("\\\"", "\"")
            .replace("\\r\\n", "\n")
            .replace("\\n", "\n")
            .replace("\\r", "\n")
            .replace("\\\\", "\\")
        s = s.replace(Regex("(?i)<br\\s*/?>"), "\n")
        s = s.replace(Regex("</?[a-zA-Z][^>]*>"), "")
        return org.jsoup.parser.Parser.unescapeEntities(s, false)
            .split('\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    /**
     * 飞卢全书书评（p.faloo.com/3_<bookId>_0_<page>.html，gbk，桌面 UA 每页约 40–50 条）。
     * 第 1 页同步抓取并解析「共X页 Y条」总数；其余页按总页数并发抓（最多 8 页）。
     */
    private fun fetchFeiluReviews(
        bookId: String,
        book: Book,
        chapter: BookChapter,
        chapterContent: String?,
    ): Result {
        fun pageUrl(p: Int) = "https://p.faloo.com/3_${bookId}_0_$p.html"
        val first = getFeiluHtml(pageUrl(1))
        var total = 0
        var pageCount = 3
        if (first != null) {
            Regex("""共(\d+)页[^）)]*?(\d+)条""").find(first)?.let { m ->
                pageCount = (m.groupValues[1].toIntOrNull() ?: 3).coerceIn(1, MAX_FEILU_PAGES)
                total = m.groupValues[2].toIntOrNull() ?: 0
            }
        }
        val pages = arrayOfNulls<String>(MAX_FEILU_PAGES)
        pages[0] = first
        if (first != null && pageCount > 1) {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
            try {
                val futures = (2..pageCount).map { p ->
                    p to pool.submit(java.util.concurrent.Callable { getFeiluHtml(pageUrl(p)) })
                }
                futures.forEach { (p, f) ->
                    runCatching { pages[p - 1] = f.get(25, TimeUnit.SECONDS) }
                }
            } finally {
                pool.shutdownNow()
            }
        }
        val comments = mutableListOf<CommentItem>()
        for (p in 1..pageCount) {
            val html = pages[p - 1] ?: continue
            html.split("<div class='litem'").drop(1).forEach { block ->
                val id = Regex("""c_CommentID='(\d+)'""").find(block)?.groupValues?.get(1) ?: return@forEach
                val nick = Regex("""c_NickName='([^']*)'""").find(block)?.groupValues?.get(1)
                    .orEmpty().ifBlank { "书友" }
                val content = Regex("""show_comment_content\('((?:\\.|[^'\\])*?)'\s*,\s*\d+\s*\)""")
                    .find(block)?.groupValues?.get(1)
                    ?.let { decodeFeiluComment(it) }.orEmpty()
                if (content.isBlank()) return@forEach
                val date = Regex("""item_footer2'>(\d{4}-\d{2}-\d{2})""").find(block)?.groupValues?.get(1).orEmpty()
                val replies = Regex("""rely_c1'>(\d+)条""").find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val likes = Regex("""rfabulous[\s\S]*?<o>(\d+)</o>""").find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                comments += CommentItem(
                    id = id,
                    paragraphIndex = FEILU_BOOK_REVIEW_PID,
                    nickName = nick,
                    avatar = "",
                    content = if (replies > 0) "$content\n（回复 $replies 条）" else content,
                    likeCount = likes,
                    time = date,
                    quoteContent = "",
                )
            }
        }
        val shown = if (total > 0) total else comments.size
        return Result(
            ok = comments.isNotEmpty(),
            site = "飞卢",
            message = if (comments.isEmpty()) "本书暂无书友书评" else "",
            total = shown,
            loaded = comments.size,
            groups = if (comments.isEmpty()) emptyList() else listOf(
                ParagraphGroup(FEILU_BOOK_REVIEW_PID, shown, comments)
            ),
            chapterTitle = chapter.title,
            localBook = isLocalBook(book),
            paragraphs = splitParagraphs(chapterContent),
        )
    }

    // ---------------- 起点（m.qidian.com，匿名可读，VIP 章同样可读） ----------------

    private fun qidianBookIdFromUrl(url: String): String? {
        if (!url.contains("qidian.com", ignoreCase = true)) return null
        val patterns = listOf(
            Regex("""qidian\.com/(?:book|info|chapter)/(\d{5,})"""),
            Regex("""[?&]bookId=(\d{5,})"""),
        )
        return patterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }
    }

    private fun qidianChapterIdFromUrl(url: String): String? {
        if (url.isBlank()) return null
        val patterns = listOf(
            Regex("""chapter/\d+/(\d{5,})"""),
            Regex("""[?&]cid=(\d{5,})"""),
            Regex("""/(\d{6,})/?$"""),
        )
        return patterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }
    }

    private fun fetchQidian(
        bookId: String,
        chapterId: String,
        chapterContent: String?,
        book: Book,
        local: Boolean,
        chapter: BookChapter,
    ): Result {
        val csrf = ensureQidianCsrf(bookId)
        val referer = "https://m.qidian.com/chapter/$bookId/$chapterId/"
        val summaryUrl =
            "https://m.qidian.com/webcommon/chapterreview/reviewsummary4m?bookId=$bookId&chapterId=$chapterId&_csrfToken=$csrf"
        val summaryJson = getQidianJson(summaryUrl, referer)
        val summaryData = summaryJson.obj("data")
            ?: return Result(ok = false, site = "起点", message = "起点本章说接口无数据", qidianBookId = bookId, localBook = local)
        if (summaryData.int("enableReview") == 0) {
            return Result(
                ok = false,
                site = "起点",
                message = "本章未开启本章说",
                qidianBookId = bookId,
                localBook = local,
            )
        }
        val total = summaryData.int("total")
        data class Segment(val paragraphId: Int, val count: Int)
        val segments = summaryData.arr("list").mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val o = el.asJsonObject
            val pid = o.int("paragraphId")
            val count = o.int("textCount").let { if (it > 0) it else o.int("reviewNum") }
            if (count <= 0) null else Segment(pid, count)
        }
        // 段落评论优先展示多的段落；-1 为章评，永远保留
        val targets = segments
            .filter { it.paragraphId == -1 || it.paragraphId > 0 }
            .sortedWith(compareByDescending<Segment> { it.paragraphId == -1 }.thenByDescending { it.count })
            .take(12)
        val paragraphs = splitParagraphs(chapterContent)
        val groups = mutableListOf<ParagraphGroup>()

        // 书友在章评/段评里发的配图（reviewlist 的 imagePre/imageDetail，实测可直连下载）。
        // 起点章节正文的插图（彩蛋章）网页匿名端不下发（只有「如图」），拿不到，改展示本章说配图。
        val images = LinkedHashSet<String>()

        for (seg in targets) {
            val listUrl =
                "https://m.qidian.com/webcommon/chapterreview/reviewlist4m?bookId=$bookId&chapterId=$chapterId&paragraphId=${seg.paragraphId}&page=1&_csrfToken=$csrf"
            val json = runCatching { getQidianJson(listUrl, referer) }.getOrNull() ?: continue
            val data = json.obj("data") ?: continue
            val comments = data.arr("list").mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val o = el.asJsonObject
                val img = o.str("imagePre").ifBlank { o.str("imageDetail") }
                if (img.startsWith("http", ignoreCase = true) && images.size < 8) images.add(img)
                parseQidianComment(o, seg.paragraphId)
            }
            if (comments.isNotEmpty()) {
                groups.add(ParagraphGroup(seg.paragraphId, seg.count, comments))
            }
        }
        val message = if (groups.isEmpty()) "本章暂无本章说" else ""
        return Result(
            ok = groups.isNotEmpty(),
            site = "起点",
            message = message,
            total = total,
            groups = groups,
            images = images.toList(),
            qidianBookId = bookId,
            chapterTitle = chapter.title,
            localBook = local,
        )
    }

    private fun ensureQidianCsrf(bookId: String): String {
        val base = "https://m.qidian.com/".toHttpUrlOrNull()!!
        cookieJar.loadForRequest(base).firstOrNull { it.name == "_csrfToken" }?.value
            ?.takeIf { it.isNotBlank() }?.let { return it }
        // 访问书籍页拿 _csrfToken cookie（匿名即可）
        runCatching {
            val req = Request.Builder()
                .url("https://m.qidian.com/book/$bookId/")
                .header("User-Agent", UA_MOBILE)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                .build()
            client.newCall(req).execute().use { resp -> resp.body?.string() }
        }
        return cookieJar.loadForRequest(base).firstOrNull { it.name == "_csrfToken" }?.value.orEmpty()
    }

    private fun getQidianJson(url: String, referer: String): JsonObject {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA_MOBILE)
            .header("Referer", referer)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
                ?: error("起点接口返回非 JSON（HTTP ${resp.code}）")
            val code = root.get("code")?.let { runCatching { it.asInt }.getOrNull() } ?: -1
            if (code != 0) {
                val msg = root.str("msg").ifBlank { "code=$code" }
                error("起点接口错误：$msg")
            }
            return root
        }
    }

    private val CHAPTER_NO_PREFIX = Regex(
        """^第\s*[【\[（(]?\s*[0-9０-９零〇一二两三四五六七八九十百千万]+\s*[】\]）)]?\s*[章节回话]\s*"""
    )
    private val VOLUME_PREFIX = Regex(
        """^第\s*[0-9０-９零〇一二两三四五六七八九十百千万]+\s*卷"""
    )
    private val PAREN_SUFFIX = Regex("""[（(【\[].*?[）)】\]]""")

    /** 去掉「第X章」前缀、括号备注后的章节名主体，用于本地书与起点目录逐章对齐。 */
    private fun chapterBody(title: String): String {
        var t = title.trim()
        t = CHAPTER_NO_PREFIX.replace(t, "")
        t = PAREN_SUFFIX.replace(t, "")
        return normalizeTitle(t)
    }

    private fun isVolumeOrCover(title: String): Boolean {
        val t = title.trim()
        return t.equals("cover", ignoreCase = true) || VOLUME_PREFIX.containsMatchIn(t)
    }

    /**
     * 本地书与起点目录顺序对齐：起点每个分卷都会从「第一章」重新编号，不能按章节号直接查。
     * 按阅读顺序单调推进，用章节名主体做精确 / 前缀匹配，返回 本地章节 index -> (起点 chapterId, 标题)。
     */
    private fun alignLocalChapters(
        book: Book,
        bookId: String,
    ): Map<Int, Pair<String, String>>? {
        val qidian = runCatching { qidianChapterList(bookId) }.getOrNull()
        return alignLocalToRemote(book, qidian)
    }

    private fun alignLocalToRemote(
        book: Book,
        qidian: List<Pair<String, String>>?,
    ): Map<Int, Pair<String, String>>? {
        if (qidian.isNullOrEmpty()) return null
        val local = runCatching { appDb.bookChapterDao.getChapterList(book.bookUrl) }.getOrNull()
        if (local.isNullOrEmpty()) return null
        val bodies = qidian.map { chapterBody(it.second) }
        val result = HashMap<Int, Pair<String, String>>()
        var last = -1
        for (ch in local) {
            val title = ch.title
            if (isVolumeOrCover(title)) continue
            val body = chapterBody(title)
            if (body.isEmpty()) continue
            var found = -1
            // 精确匹配
            for (j in last + 1 until qidian.size) {
                if (bodies[j] == body) {
                    found = j
                    break
                }
            }
            // 前缀互相包含（起点章节标题常带「（求月票）」等后缀，本地常省略）
            if (found < 0 && body.length >= 2) {
                for (j in last + 1 until qidian.size) {
                    val qb = bodies[j]
                    if (qb.length >= 2 && (qb.startsWith(body) || body.startsWith(qb))) {
                        found = j
                        break
                    }
                }
            }
            if (found >= 0) {
                val (cid, qTitle) = qidian[found]
                result[ch.index] = cid to qTitle
                last = found
            }
        }
        return if (result.isEmpty()) null else result
    }

    /** 本地书匹配起点章节：优先按章节名，其次按目录位置。返回 chapterId 与标题。 */
    private fun matchQidianChapter(bookId: String, chapter: BookChapter): Pair<String, String>? {
        val chapters = runCatching { qidianChapterList(bookId) }.getOrNull().orEmpty()
        return matchRemoteChapter(chapters, chapter)
    }

    private fun matchRemoteChapter(chapters: List<Pair<String, String>>, chapter: BookChapter): Pair<String, String>? {
        if (chapters.isEmpty()) return null
        val localTitle = chapter.title.trim()
        val normLocal = normalizeTitle(localTitle)
        if (normLocal.isNotBlank()) {
            chapters.firstOrNull { normalizeTitle(it.second) == normLocal }?.let { return it.first to it.second }
            chapters.firstOrNull { (_, t) ->
                val n = normalizeTitle(t)
                n.length >= 4 && normLocal.length >= 4 && (n.contains(normLocal) || normLocal.contains(n))
            }?.let { return it.first to it.second }
        }
        // 章节号匹配（"第0001章 机心" / "第一章 机心" 都能对上）
        val localNo = parseChapterNumber(localTitle)
        if (localNo != null) {
            chapters.firstOrNull { parseChapterNumber(it.second) == localNo }?.let { return it.first to it.second }
        }
        // 位置兜底：本地目录去掉卷名后按顺序对齐
        return chapters.getOrNull(chapter.index)
    }

    /** 提取「第XXX章/节/回」里的章节号，支持阿拉伯数字与中文数字。 */
    private fun parseChapterNumber(title: String): Int? {
        val m = Regex("""第\s*[【\[（(]?\s*([0-9０-９零〇一二两三四五六七八九十百千万]+)\s*[】\]）)]?\s*[章节回话]""").find(title)
            ?: return null
        val raw = m.groupValues[1].map { c ->
            if (c in '０'..'９') ('0' + (c - '０')) else c
        }.joinToString("")
        raw.toIntOrNull()?.let { return it }
        val digits = mapOf(
            '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        val units = mapOf('十' to 10, '百' to 100, '千' to 1000, '万' to 10000)
        var total = 0
        var section = 0
        var number = 0
        for (c in raw) {
            val d = digits[c]
            if (d != null) {
                number = d
            } else {
                val unit = units[c] ?: continue
                if (unit == 10000) {
                    total = (total + section + number) * unit
                    section = 0
                    number = 0
                } else {
                    if (number == 0 && unit == 10) number = 1
                    section += number * unit
                    number = 0
                }
            }
        }
        val result = total + section + number
        return if (result > 0) result else null
    }

    private fun qidianChapterList(bookId: String): List<Pair<String, String>> {
        val csrf = ensureQidianCsrf(bookId)
        val url = "https://m.qidian.com/majax/book/category?bookId=$bookId&_csrfToken=$csrf"
        val root = getQidianJson(url, "https://m.qidian.com/book/$bookId/")
        val vs = root.obj("data")?.arr("vs") ?: return emptyList()
        val list = mutableListOf<Pair<String, String>>()
        vs.forEach { v ->
            if (v.isJsonObject) {
                v.asJsonObject.arr("cs").forEach { c ->
                    if (c.isJsonObject) {
                        val o = c.asJsonObject
                        val id = o.str("id")
                        if (id.isNotBlank()) list.add(id to o.str("cN"))
                    }
                }
            }
        }
        return list
    }

    // ---------------- 番茄（App 端 commentapi，匿名设备签名） ----------------

    private data class FanqieTarget(val bookId: String, val chapterId: String, val local: Boolean)

    private fun fanqieBookIdFromUrl(url: String): String? {
        if (!url.contains("fanqie", ignoreCase = true)) return null
        val patterns = listOf(
            Regex("""[?&]bookId=(\d{5,})"""),
            Regex("""fanqienovel\.com/(?:page|book|info)/(\d{5,})"""),
        )
        return patterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }
    }

    private fun fanqieChapterIdFromUrl(url: String): String? {
        if (url.isBlank()) return null
        val patterns = listOf(
            Regex("""fanqienovel\.com/reader/(\d{5,})"""),
            Regex("""[?&](?:itemId|item_id|chapterId)=(\d{5,})"""),
            Regex("""/(\d{6,})/?$"""),
        )
        return patterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }
    }

    /** 解析番茄 bookId/itemId（在线番茄书 或 本地书匹配番茄同名书）。 */
    private fun resolveFanqieTarget(book: Book, chapter: BookChapter): FanqieTarget? {
        val online = book.bookUrl.startsWith("http", ignoreCase = true)
        if (online) {
            val bookId = fanqieBookIdFromUrl(book.bookUrl) ?: return null
            val chapterId = fanqieChapterIdFromUrl(chapter.url) ?: return null
            return FanqieTarget(bookId, chapterId, false)
        }
        val cachedId = fanqieBookIdCache[book.bookUrl]
        val missAt = fanqieMissCache[book.bookUrl]
        val matched = when {
            cachedId != null -> cachedId
            missAt != null && System.currentTimeMillis() - missAt < CACHE_TTL_MS -> null
            else -> {
                val id = searchFanqieBookId(book.name, book.author)
                if (id != null) {
                    fanqieBookIdCache[book.bookUrl] = id
                } else {
                    if (fanqieMissCache.size >= 60) fanqieMissCache.clear()
                    fanqieMissCache[book.bookUrl] = System.currentTimeMillis()
                }
                id
            }
        } ?: return null
        val alignKey = "${book.bookUrl}|$matched"
        val aligned = fanqieAlignCache[alignKey]
            ?: alignLocalToRemote(book, runCatching { fanqieChapterList(matched) }.getOrNull())
                ?.also { fanqieAlignCache[alignKey] = it }
        val chapterId = (aligned?.get(chapter.index) ?: matchRemoteChapter(fanqieChapterList(matched), chapter))?.first
            ?: return null
        return FanqieTarget(matched, chapterId, true)
    }

    /** 番茄搜书：SSDK 公开搜索接口，按书名 + 作者匹配。 */
    private fun searchFanqieBookId(bookName: String, author: String): String? {
        if (bookName.isBlank()) return null
        return runCatching {
            val keyword = URLEncoder.encode(bookName.trim(), "UTF-8")
            val url = "https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/" +
                "?aid=1967&app_name=novelapp&device_platform=android&version_code=57700" +
                "&update_version_code=57700&channel=0&version_name=5.7.7&q=$keyword&count=10&offset=0"
            val req = Request.Builder().url(url)
                .header("User-Agent", UA_MOBILE)
                .header("Referer", "https://api.fanqiesdk.com/")
                .header("Accept", "application/json, text/plain, */*")
                .build()
            val body = client.newCall(req).execute().use { it.body?.string().orEmpty() }
            val root = JsonParser.parseString(body).asJsonObject
            val arr = root.obj("data")?.arr("ret_data") ?: return null
            data class Candidate(val bid: String, val name: String, val author: String)
            val candidates = arr.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val o = el.asJsonObject
                val bid = o.str("book_id")
                val name = o.str("title").trim()
                if (bid.isBlank() || name.isBlank()) null else Candidate(bid, name, o.str("author").trim())
            }
            val targetName = normalizeName(bookName)
            val targetAuthor = normalizeName(author)
            fun authorOk(c: Candidate) = targetAuthor.isBlank() || normalizeName(c.author) == targetAuthor
            candidates.firstOrNull { normalizeName(it.name) == targetName && authorOk(it) }?.bid
                ?: candidates.firstOrNull {
                    authorOk(it) && (normalizeName(it.name).contains(targetName) || targetName.contains(normalizeName(it.name)))
                }?.bid
        }.getOrNull()
    }

    private fun fanqieChapterList(bookId: String): List<Pair<String, String>> {
        val url = "https://fanqienovel.com/api/reader/directory/detail?bookId=$bookId&enter_from=0"
        val req = Request.Builder().url(url)
            .header("User-Agent", UA_MOBILE)
            .header("Referer", "https://fanqienovel.com/")
            .header("Accept", "application/json, text/plain, */*")
            .build()
        val body = client.newCall(req).execute().use { it.body?.string().orEmpty() }
        val root = JsonParser.parseString(body).asJsonObject
        val data = root.obj("data") ?: return emptyList()
        val vols = data.get("chapterListWithVolume")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return emptyList()
        val list = mutableListOf<Pair<String, String>>()
        vols.forEach { vol ->
            if (vol.isJsonArray) {
                vol.asJsonArray.forEach { ch ->
                    if (ch.isJsonObject) {
                        val o = ch.asJsonObject
                        val id = o.str("itemId")
                        if (id.isNotBlank()) list.add(id to o.str("title"))
                    }
                }
            }
        }
        return list
    }

    /** 番茄段评统计（para_index → count）按段落文本映射成气泡表。 */
    /**
     * 番茄正文段落：本地书正文常带首行章节标题（阅读器渲染时会去掉），番茄 para_index
     * 是对正文段（不含标题）从 0 起编号的；这里把标题行剥掉，让「第 N 段」与番茄一致。
     */
    private fun fanqieBodyParagraphs(chapter: BookChapter, paragraphs: List<String>): List<String> {
        if (paragraphs.isEmpty()) return paragraphs
        val titleKey = paragraphKey(chapter.title)
        if (titleKey.isEmpty()) return paragraphs
        val firstKey = paragraphKey(paragraphs[0])
        if (firstKey == titleKey || (firstKey.length <= titleKey.length + 6 && firstKey.contains(titleKey))) {
            return paragraphs.drop(1)
        }
        return paragraphs
    }

    /**
     * 番茄段评落点：para_index 从 0 起，对应正文段（不含标题）0-based。
     * 阅读器气泡的 paragraphId 统一按 1 起编号：paragraphId = para_index + 1。
     */
    private fun fanqieStatMap(stats: Map<Int, Int>, bodyParagraphs: List<String>): Map<String, ParagraphCommentStat> {
        val keys = bodyParagraphs.map { paragraphKey(it) }
        val dup = HashMap<String, Int>()
        keys.forEach { k -> if (k.isNotEmpty()) dup[k] = (dup[k] ?: 0) + 1 }
        val map = HashMap<String, ParagraphCommentStat>()
        stats.forEach { (paraIndex, count) ->
            if (paraIndex >= 0 && count > 0) {
                val pk = keys.getOrNull(paraIndex).orEmpty()
                // 同章重复段落无法区分，宁可不显示也不能张冠李戴
                if (pk.isNotEmpty() && dup[pk] == 1) map[pk] = ParagraphCommentStat(paraIndex + 1, count)
            }
        }
        return map
    }

    private fun fanqieCommentItem(c: FanqieReadingApi.FanqieComment, paragraphIndex: Int): CommentItem =
        CommentItem(
            id = c.id,
            paragraphIndex = paragraphIndex,
            nickName = c.nickName,
            avatar = c.avatar,
            content = c.content,
            likeCount = c.likeCount,
            time = formatTime((c.timeSec * 1000).toString()),
            quoteContent = "",
            imageUrl = c.images.firstOrNull().orEmpty(),
            replyCount = c.replyCount,
            replies = c.replies.map { fanqieCommentItem(it, paragraphIndex) },
            replyToName = c.replyToName,
        )

    /** 单段番茄段评（游标翻页，最多 12 页 × 20 条，hasMore 提前断）。 */
    private fun loadFanqieParagraph(
        target: FanqieTarget,
        chapter: BookChapter,
        paragraphIndex: Int,
        paragraphs: List<String>,
    ): Result {
        return try {
            val paraIndex = paragraphIndex - 1
            if (paraIndex < 0) {
                return Result(ok = false, site = "番茄", message = "段落序号无效", paragraphs = paragraphs, localBook = target.local)
            }
            val all = ArrayList<FanqieReadingApi.FanqieComment>()
            var cursor = ""
            var total = 0
            var pages = 0
            while (pages < 12) {
                val page = FanqieReadingApi.commentList(target.bookId, target.chapterId, paraIndex, cursor)
                if (pages == 0) total = page.total
                all.addAll(page.comments)
                pages++
                if (!page.hasMore || page.cursor.isBlank() || page.cursor == cursor || page.comments.isEmpty()) break
                cursor = page.cursor
            }
            // 与段末气泡同源：气泡数字取自 idea/list 的 count
            val summaryCount = runCatching {
                FanqieReadingApi.commentStats(target.chapterId)[paraIndex] ?: 0
            }.getOrDefault(0)
            val comments = all.map { fanqieCommentItem(it, paragraphIndex) }
            val groups = if (comments.isEmpty()) emptyList() else listOf(
                ParagraphGroup(paragraphIndex, comments.size, comments)
            )
            Result(
                ok = comments.isNotEmpty(),
                site = "番茄",
                message = if (comments.isEmpty()) "该段暂无书友评论" else "",
                total = when {
                    summaryCount > 0 -> summaryCount
                    total > 0 -> total
                    else -> comments.size
                },
                loaded = comments.size,
                groups = groups,
                chapterTitle = chapter.title,
                localBook = target.local,
                paragraphs = paragraphs,
            )
        } catch (e: Exception) {
            Result(
                ok = false, site = "番茄",
                message = "番茄本章说获取失败：${e.localizedMessage ?: "网络异常"}",
                paragraphs = paragraphs, localBook = target.local,
            )
        }
    }

    /** 整章番茄本章说（更多操作 → 本章说）：评论最多的前 12 段。 */
    private fun fetchFanqie(
        target: FanqieTarget,
        chapter: BookChapter,
        chapterContent: String?,
        local: Boolean,
    ): Result {
        val paragraphs = fanqieBodyParagraphs(chapter, splitParagraphs(chapterContent))
        return try {
            val stats = FanqieReadingApi.commentStats(target.chapterId)
            if (stats.isEmpty()) {
                return Result(ok = false, site = "番茄", message = "本章暂无本章说", paragraphs = paragraphs, localBook = local)
            }
            val groups = mutableListOf<ParagraphGroup>()
            stats.entries.sortedByDescending { it.value }.take(12).forEach { (paraIndex, cnt) ->
                val page = runCatching {
                    FanqieReadingApi.commentList(target.bookId, target.chapterId, paraIndex)
                }.getOrNull() ?: return@forEach
                val pid = paraIndex + 1
                val comments = page.comments.map { fanqieCommentItem(it, pid) }
                if (comments.isNotEmpty()) groups.add(ParagraphGroup(pid, cnt, comments))
            }
            Result(
                ok = groups.isNotEmpty(),
                site = "番茄",
                message = if (groups.isEmpty()) "本章暂无本章说" else "",
                total = stats.values.sum(),
                groups = groups,
                chapterTitle = chapter.title,
                localBook = local,
                paragraphs = paragraphs,
            )
        } catch (e: Exception) {
            Result(
                ok = false, site = "番茄",
                message = "番茄本章说获取失败：${e.localizedMessage ?: "网络异常"}",
                paragraphs = paragraphs, localBook = local,
            )
        }
    }

    // ---------------- 刺猬猫（App 端 app1.hbooker.com：登录后只读间贴） ----------------

    private data class CiweimaoTarget(val bookId: String, val chapterId: String, val local: Boolean)

    private fun isCiweimaoBook(book: Book): Boolean =
        book.bookUrl.contains("ciweimao", ignoreCase = true) ||
            book.bookUrl.contains("hbooker", ignoreCase = true) ||
            book.origin.contains("ciweimao", ignoreCase = true) ||
            book.origin.contains("hbooker", ignoreCase = true)

    private fun ciweimaoChapters(bookId: String): List<Pair<String, String>> =
        runCatching { CiweimaoReadingApi.chapterList(bookId) }
            .getOrDefault(emptyList())
            .map { it.id to it.title }

    /** 解析刺猬猫目标：在线刺猬猫书按 bookUrl / chapter.url；其它书按书名 + 作者搜索刺猬猫同名书再对齐章节。未配置令牌返回 null。 */
    private fun resolveCiweimaoTarget(book: Book, chapter: BookChapter): CiweimaoTarget? {
        if (!CiweimaoReadingApi.isConfigured()) return null
        val onlineBookId = CiweimaoReadingApi.bookIdFromUrl(book.bookUrl)
        if (onlineBookId != null) {
            val chapterId = CiweimaoReadingApi.chapterIdFromUrl(chapter.url)
                ?: matchRemoteChapter(ciweimaoChapters(onlineBookId), chapter)?.first
                ?: return null
            return CiweimaoTarget(onlineBookId, chapterId, false)
        }
        val cachedId = cwBookIdCache[book.bookUrl]
        val missAt = cwBookMissCache[book.bookUrl]
        val matched = when {
            cachedId != null -> cachedId
            missAt != null && System.currentTimeMillis() - missAt < CACHE_TTL_MS -> null
            else -> {
                val id = CiweimaoReadingApi.searchBookId(book.name, book.author)
                if (id != null) {
                    cwBookIdCache[book.bookUrl] = id
                } else {
                    if (cwBookMissCache.size >= 60) cwBookMissCache.clear()
                    cwBookMissCache[book.bookUrl] = System.currentTimeMillis()
                }
                id
            }
        } ?: return null
        val chapters = ciweimaoChapters(matched)
        if (chapters.isEmpty()) return null
        val alignKey = "${book.bookUrl}|$matched"
        val aligned = cwAlignCache[alignKey]
            ?: alignLocalToRemote(book, chapters)?.also { cwAlignCache[alignKey] = it }
        val chapterId = (aligned?.get(chapter.index)?.first ?: matchRemoteChapter(chapters, chapter)?.first)
            ?: return null
        return CiweimaoTarget(matched, chapterId, isLocalBook(book))
    }

    /**
     * 刺猬猫气泡表：get_tsukkomi_num 的 paragraph_index 0 是标题、1 起是正文段
     * （与阅读器 1 起的正文段号一致，直接作 paragraphId）。同章重复段落不显示。
     */
    private fun ciweimaoStatMap(
        target: CiweimaoTarget,
        bodyParagraphs: List<String>,
    ): Map<String, ParagraphCommentStat> {
        val stats = CiweimaoReadingApi.paragraphStats(target.chapterId)
        if (stats.isEmpty()) return emptyMap()
        val keys = bodyParagraphs.map { paragraphKey(it) }
        val dup = HashMap<String, Int>()
        keys.forEach { k -> if (k.isNotEmpty()) dup[k] = (dup[k] ?: 0) + 1 }
        val map = HashMap<String, ParagraphCommentStat>()
        stats.forEach { st ->
            val p = st.paragraphIndex
            if (p >= 1 && st.count > 0) {
                val pk = keys.getOrNull(p - 1).orEmpty()
                if (pk.isNotEmpty() && dup[pk] == 1) map[pk] = ParagraphCommentStat(p, st.count)
            }
        }
        return map
    }

    private fun formatCiweimaoTime(raw: String): String {
        if (raw.isBlank()) return ""
        val num = raw.trim().toLongOrNull() ?: return raw
        return formatTime(if (num < 10_000_000_000L) (num * 1000).toString() else num.toString())
    }

    private fun ciweimaoCommentItem(t: CiweimaoReadingApi.Tsukkomi, paragraphIndex: Int): CommentItem =
        CommentItem(
            id = t.id,
            paragraphIndex = paragraphIndex,
            nickName = t.readerName.ifBlank { "书友" },
            avatar = t.avatar,
            content = t.content,
            likeCount = t.likeCount,
            time = formatCiweimaoTime(t.ctime),
            quoteContent = "",
            replyCount = t.replyNum,
        )

    /** 单段刺猬猫间贴（page 从 0 起，每页 100 条，最多 12 页）。 */
    private fun loadCiweimaoParagraph(
        target: CiweimaoTarget,
        chapter: BookChapter,
        paragraphIndex: Int,
        paragraphs: List<String>,
    ): Result {
        if (!CiweimaoReadingApi.isConfigured()) {
            return Result(ok = false, site = "刺猬猫", message = "刺猬猫本章说需先在设置里填写登录令牌", paragraphs = paragraphs, localBook = target.local)
        }
        if (paragraphIndex < 1) {
            return Result(ok = false, site = "刺猬猫", message = "段落序号无效", paragraphs = paragraphs, localBook = target.local)
        }
        return try {
            val all = ArrayList<CiweimaoReadingApi.Tsukkomi>()
            var total = 0
            var page = 0
            while (page < 12) {
                val r = CiweimaoReadingApi.paragraphComments(target.chapterId, paragraphIndex, page)
                if (page == 0) total = r.total
                all.addAll(r.items)
                page++
                if (r.items.isEmpty() || r.items.size < 100) break
            }
            val summaryCount = runCatching {
                CiweimaoReadingApi.paragraphStats(target.chapterId)
                    .firstOrNull { it.paragraphIndex == paragraphIndex }?.count ?: 0
            }.getOrDefault(0)
            val comments = all.map { ciweimaoCommentItem(it, paragraphIndex) }
            val groups = if (comments.isEmpty()) emptyList() else listOf(
                ParagraphGroup(paragraphIndex, comments.size, comments)
            )
            Result(
                ok = comments.isNotEmpty(),
                site = "刺猬猫",
                message = if (comments.isEmpty()) "该段暂无书友间贴" else "",
                total = when {
                    summaryCount > 0 -> summaryCount
                    total > 0 -> total
                    else -> comments.size
                },
                loaded = comments.size,
                groups = groups,
                chapterTitle = chapter.title,
                localBook = target.local,
                paragraphs = paragraphs,
            )
        } catch (e: Exception) {
            Result(
                ok = false, site = "刺猬猫",
                message = "刺猬猫本章说获取失败：${e.localizedMessage ?: "网络异常"}",
                paragraphs = paragraphs, localBook = target.local,
            )
        }
    }

    /** 整章刺猬猫间贴（更多操作 → 本章说）：间贴最多的前 12 段。 */
    private fun fetchCiweimao(
        target: CiweimaoTarget,
        chapter: BookChapter,
        chapterContent: String?,
        local: Boolean,
    ): Result {
        val paragraphs = fanqieBodyParagraphs(chapter, splitParagraphs(chapterContent))
        return try {
            val stats = CiweimaoReadingApi.paragraphStats(target.chapterId)
            if (stats.isEmpty()) {
                return Result(ok = false, site = "刺猬猫", message = "本章暂无间贴", paragraphs = paragraphs, localBook = local)
            }
            val groups = mutableListOf<ParagraphGroup>()
            stats.filter { it.paragraphIndex >= 1 && it.count > 0 }
                .sortedByDescending { it.count }
                .take(12)
                .forEach { st ->
                    val r = runCatching {
                        CiweimaoReadingApi.paragraphComments(target.chapterId, st.paragraphIndex, 0)
                    }.getOrNull() ?: return@forEach
                    val comments = r.items.map { ciweimaoCommentItem(it, st.paragraphIndex) }
                    if (comments.isNotEmpty()) groups.add(ParagraphGroup(st.paragraphIndex, st.count, comments))
                }
            Result(
                ok = groups.isNotEmpty(),
                site = "刺猬猫",
                message = if (groups.isEmpty()) "本章暂无间贴" else "",
                total = stats.sumOf { it.count },
                groups = groups,
                chapterTitle = chapter.title,
                localBook = local,
                paragraphs = paragraphs,
            )
        } catch (e: Exception) {
            Result(
                ok = false, site = "刺猬猫",
                message = "刺猬猫本章说获取失败：${e.localizedMessage ?: "网络异常"}",
                paragraphs = paragraphs, localBook = local,
            )
        }
    }

    /** 刺猬猫楼中楼：点「查看全部 N 条回复」按需拉 get_paragraph_tsukkomi_reply_list（每页 12 条，page 0 起）。 */
    private suspend fun loadCiweimaoReplies(
        book: Book,
        chapterIndex: Int,
        tsukkomiId: String,
        page: Int,
    ): ReplyPage {
        return runCatching {
            val rp = CiweimaoReadingApi.paragraphReplies(tsukkomiId, (page - 1).coerceAtLeast(0), 12)
            if (!rp.ok) {
                return@runCatching ReplyPage(
                    ok = false, page = page, isEnd = true,
                    message = rp.message.ifBlank { "回复获取失败" },
                )
            }
            val items = rp.items.map { r ->
                CommentItem(
                    id = r.id,
                    paragraphIndex = 0,
                    nickName = r.readerName.ifBlank { "书友" },
                    avatar = r.avatar,
                    content = r.content,
                    likeCount = r.likeCount,
                    time = formatCiweimaoTime(r.ctime),
                    quoteContent = "",
                    replyToName = r.replyToName,
                )
            }
            ReplyPage(
                ok = true,
                page = page,
                total = if (rp.total > 0) rp.total else items.size,
                isEnd = rp.isEnd || items.isEmpty(),
                items = items,
            )
        }.getOrElse { e ->
            wbcc("loadCiweimaoReplies err: ${e.localizedMessage}")
            ReplyPage(ok = false, page = page, isEnd = true, message = e.localizedMessage ?: "回复获取失败")
        }
    }

    // ---------------- 七猫 / 书旗（免费站，含起点收费书的免费版段评） ----------------

    private data class QimaoTarget(
        val bookId: String,
        val chapterId: String,
        val chapterMd5: String,
        val local: Boolean,
    )

    private data class ShuqiTarget(val bookId: String, val chapterId: String, val local: Boolean)

    private fun httpsUrl(u: String): String =
        if (u.startsWith("http://", ignoreCase = true)) "https://" + u.substring(7) else u

    private fun isLocalBook(book: Book): Boolean = !book.bookUrl.startsWith("http", ignoreCase = true)

    private fun qmCachedBookId(book: Book): String? {
        qmBookIdCache[book.bookUrl]?.takeIf { it.isNotBlank() }?.let { return it }
        val missAt = qmBookMissCache[book.bookUrl]
        if (missAt != null && System.currentTimeMillis() - missAt < CACHE_TTL_MS) return null
        val res = runCatching { QimaoShuqiApi.qmSearch(book.name, book.author) }
        val id = res.getOrNull()?.id
        wbcc("qmSearch name=${book.name} author=${book.author} id=$id err=${res.exceptionOrNull()?.localizedMessage}")
        if (id.isNullOrBlank()) {
            if (qmBookMissCache.size >= 60) qmBookMissCache.clear()
            qmBookMissCache[book.bookUrl] = System.currentTimeMillis()
            return null
        }
        qmBookIdCache[book.bookUrl] = id
        return id
    }

    private fun qmChapters(bookId: String): List<QimaoShuqiApi.Chapter> {
        qmChapterCache[bookId]?.let { return it }
        val res = runCatching { QimaoShuqiApi.qmChapters(bookId) }
        val list = res.getOrDefault(emptyList())
        wbcc("qmChapters book=$bookId size=${list.size} first=${list.firstOrNull()?.title} err=${res.exceptionOrNull()?.localizedMessage}")
        if (list.isNotEmpty()) {
            if (qmChapterCache.size >= 30) qmChapterCache.clear()
            qmChapterCache[bookId] = list
        }
        return list
    }

    /** 解析七猫目标：在线七猫书 / 本地书（或其它书源）按书名 + 作者匹配七猫同名书，再按章节名对齐。 */
    private fun resolveQimaoTarget(book: Book, chapter: BookChapter): QimaoTarget? {
        val bookId = qmCachedBookId(book) ?: return null
        val chapters = qmChapters(bookId)
        if (chapters.isEmpty()) return null
        val pairs = chapters.map { it.id to it.title }
        val alignKey = "${book.bookUrl}|$bookId"
        val aligned = qmAlignCache[alignKey]
            ?: alignLocalToRemote(book, pairs)?.also { qmAlignCache[alignKey] = it }
        val matched = aligned?.get(chapter.index) ?: matchRemoteChapter(pairs, chapter)
        wbcc("qmResolve book=$bookId chs=${chapters.size} aligned=${aligned?.size} idx=${chapter.index} title=${chapter.title} matched=${matched?.first}/${matched?.second}")
        val chapterId = matched?.first ?: return null
        val md5 = chapters.firstOrNull { it.id == chapterId }?.md5.orEmpty()
        if (md5.isBlank()) return null
        return QimaoTarget(bookId, chapterId, md5, isLocalBook(book))
    }

    private fun sqCachedBookId(book: Book): String? {
        sqBookIdCache[book.bookUrl]?.takeIf { it.isNotBlank() }?.let { return it }
        val missAt = sqBookMissCache[book.bookUrl]
        if (missAt != null && System.currentTimeMillis() - missAt < CACHE_TTL_MS) return null
        val res = runCatching { QimaoShuqiApi.sqSearch(book.name, book.author) }
        val id = res.getOrNull()?.id
        wbcc("sqSearch name=${book.name} author=${book.author} id=$id err=${res.exceptionOrNull()?.localizedMessage}")
        if (id.isNullOrBlank()) {
            if (sqBookMissCache.size >= 60) sqBookMissCache.clear()
            sqBookMissCache[book.bookUrl] = System.currentTimeMillis()
            return null
        }
        sqBookIdCache[book.bookUrl] = id
        return id
    }

    private fun sqChapters(bookId: String): List<QimaoShuqiApi.Chapter> {
        sqChapterCache[bookId]?.let { return it }
        val res = runCatching { QimaoShuqiApi.sqChapters(bookId) }
        val list = res.getOrDefault(emptyList())
        wbcc("sqChapters book=$bookId size=${list.size} first=${list.firstOrNull()?.title} err=${res.exceptionOrNull()?.localizedMessage}")
        if (list.isNotEmpty()) {
            if (sqChapterCache.size >= 30) sqChapterCache.clear()
            sqChapterCache[bookId] = list
        }
        return list
    }

    /** 解析书旗目标：在线书旗书 / 本地书（或其它书源）按书名 + 作者匹配书旗同名书，再按章节名对齐。 */
    private fun resolveShuqiTarget(book: Book, chapter: BookChapter): ShuqiTarget? {
        val bookId = sqCachedBookId(book) ?: return null
        val chapters = sqChapters(bookId)
        if (chapters.isEmpty()) return null
        val pairs = chapters.map { it.id to it.title }
        val alignKey = "${book.bookUrl}|$bookId"
        val aligned = sqAlignCache[alignKey]
            ?: alignLocalToRemote(book, pairs)?.also { sqAlignCache[alignKey] = it }
        val matched = aligned?.get(chapter.index) ?: matchRemoteChapter(pairs, chapter)
        wbcc("sqResolve book=$bookId chs=${chapters.size} aligned=${aligned?.size} idx=${chapter.index} title=${chapter.title} matched=${matched?.first}/${matched?.second}")
        val chapterId = matched?.first ?: return null
        return ShuqiTarget(bookId, chapterId, isLocalBook(book))
    }

    private fun sqParagraphs(bookId: String, chapterId: String): List<QimaoShuqiApi.Paragraph> {
        val key = "$bookId|$chapterId"
        sqParaCache[key]?.let { return it }
        val res = runCatching { QimaoShuqiApi.sqParagraphs(bookId, chapterId) }
        val list = res.getOrDefault(emptyList())
        wbcc("sqParagraphs book=$bookId ch=$chapterId size=${list.size} withC=${list.count { it.count > 0 }} err=${res.exceptionOrNull()?.localizedMessage}")
        if (list.isNotEmpty()) {
            if (sqParaCache.size >= 80) sqParaCache.clear()
            sqParaCache[key] = list
        }
        return list
    }

    /**
     * 七猫气泡表：p = md5(trim(段落正文)).take(8)，与段落顺序无关，直接用本地正文段落算 hash 匹配。
     * 同章重复段落无法区分，宁可不显示。
     */
    private fun qimaoStatMap(
        target: QimaoTarget,
        bodyParagraphs: List<String>,
    ): Map<String, ParagraphCommentStat> {
        val bubbles = QimaoShuqiApi.qmBubbles(target.bookId, target.chapterId, target.chapterMd5)
        if (bubbles.isEmpty()) return emptyMap()
        val keys = bodyParagraphs.map { paragraphKey(it) }
        val dup = HashMap<String, Int>()
        keys.forEach { k -> if (k.isNotEmpty()) dup[k] = (dup[k] ?: 0) + 1 }
        val map = HashMap<String, ParagraphCommentStat>()
        bodyParagraphs.forEachIndexed { idx, text ->
            val pk = keys[idx]
            if (pk.isEmpty() || dup[pk] != 1) return@forEachIndexed
            val c = bubbles[QimaoShuqiApi.qmParagraphHash(text)] ?: 0
            if (c > 0) map[pk] = ParagraphCommentStat(idx + 1, c)
        }
        return map
    }

    /**
     * 书旗气泡表：段落表 orderId 是 1 起的正文段号（实测 orderId 0 是章节标题行，orderId k 对应 bodyParagraphs[k-1]），
     * 与阅读器 1 起的段落气泡编号一致，直接作为 paragraphId。
     */
    private fun shuqiStatMap(
        target: ShuqiTarget,
        bodyParagraphs: List<String>,
    ): Map<String, ParagraphCommentStat> {
        val paras = sqParagraphs(target.bookId, target.chapterId)
        if (paras.isEmpty()) return emptyMap()
        val keys = bodyParagraphs.map { paragraphKey(it) }
        val dup = HashMap<String, Int>()
        keys.forEach { k -> if (k.isNotEmpty()) dup[k] = (dup[k] ?: 0) + 1 }
        val map = HashMap<String, ParagraphCommentStat>()
        paras.forEach { p ->
            if (p.count > 0 && p.orderId >= 1) {
                val pk = keys.getOrNull(p.orderId - 1).orEmpty()
                if (pk.isNotEmpty() && dup[pk] == 1) map[pk] = ParagraphCommentStat(p.orderId, p.count)
            }
        }
        return map
    }

    private fun qimaoCommentItem(c: QimaoShuqiApi.Comment, paragraphIndex: Int): CommentItem =
        CommentItem(
            id = c.id,
            paragraphIndex = paragraphIndex,
            nickName = c.nick.ifBlank { "书友" },
            avatar = httpsUrl(c.avatar),
            content = c.content,
            likeCount = c.likeCount,
            time = c.time,
            quoteContent = "",
        )

    private fun shuqiCommentItem(c: QimaoShuqiApi.Comment, paragraphIndex: Int): CommentItem =
        CommentItem(
            id = c.id,
            paragraphIndex = paragraphIndex,
            nickName = c.nick.ifBlank { "书友" },
            avatar = httpsUrl(c.avatar),
            content = c.content,
            likeCount = c.likeCount,
            time = c.time,
            quoteContent = if (c.replyTo.isNotBlank()) "回复 @${c.replyTo}" else "",
        )

    /** 单段七猫段评（最多翻 12 页；段落 hash 由该段正文算出）。 */
    private fun loadQimaoParagraph(
        target: QimaoTarget,
        chapter: BookChapter,
        paragraphIndex: Int,
        bodyParagraphs: List<String>,
    ): Result {
        return try {
            val text = bodyParagraphs.getOrNull(paragraphIndex - 1)
            if (text.isNullOrBlank()) {
                return Result(
                    ok = false, site = "七猫", message = "段落序号无效",
                    paragraphs = bodyParagraphs, localBook = target.local,
                )
            }
            val hash = QimaoShuqiApi.qmParagraphHash(text)
            val all = ArrayList<QimaoShuqiApi.Comment>()
            var next = ""
            var total = 0
            var pages = 0
            while (pages < 12 && hash.isNotEmpty()) {
                val page = QimaoShuqiApi.qmComments(target.bookId, target.chapterId, hash, next)
                if (pages == 0) total = page.total
                all.addAll(page.comments)
                pages++
                if (page.next.isBlank() || page.next == next || page.comments.isEmpty()) break
                next = page.next
            }
            val summaryCount = runCatching {
                QimaoShuqiApi.qmBubbles(target.bookId, target.chapterId, target.chapterMd5)[hash] ?: 0
            }.getOrDefault(0)
            val comments = all.map { qimaoCommentItem(it, paragraphIndex) }
            Result(
                ok = comments.isNotEmpty(),
                site = "七猫",
                message = if (comments.isEmpty()) "该段暂无书友评论" else "",
                total = when {
                    summaryCount > 0 -> summaryCount
                    total > 0 -> total
                    else -> comments.size
                },
                loaded = comments.size,
                groups = if (comments.isEmpty()) emptyList() else listOf(
                    ParagraphGroup(paragraphIndex, comments.size, comments)
                ),
                chapterTitle = chapter.title,
                localBook = target.local,
                paragraphs = bodyParagraphs,
            )
        } catch (e: Exception) {
            Result(
                ok = false, site = "七猫",
                message = "七猫本章说获取失败：${e.localizedMessage ?: "网络异常"}",
                paragraphs = bodyParagraphs, localBook = target.local,
            )
        }
    }

    /** 单段书旗段评（段落表 orderId 1 起对应正文段号，同 paragraphIndex；itemIndex 翻页最多 8 页）。 */
    private fun loadShuqiParagraph(
        target: ShuqiTarget,
        chapter: BookChapter,
        paragraphIndex: Int,
        bodyParagraphs: List<String>,
    ): Result {
        return try {
            if (paragraphIndex < 1) {
                return Result(
                    ok = false, site = "书旗", message = "段落序号无效",
                    paragraphs = bodyParagraphs, localBook = target.local,
                )
            }
            val paras = sqParagraphs(target.bookId, target.chapterId)
            val para = paras.firstOrNull { it.orderId == paragraphIndex }
                ?: return Result(
                    ok = false, site = "书旗", message = "该段暂无书友评论",
                    paragraphs = bodyParagraphs, localBook = target.local,
                )
            val all = ArrayList<QimaoShuqiApi.Comment>()
            var idx = 0
            var pages = 0
            while (pages < 8) {
                val page = QimaoShuqiApi.sqComments(target.bookId, target.chapterId, para.paragraphId, idx)
                all.addAll(page.comments)
                pages++
                if (page.next.isBlank() || page.comments.isEmpty()) break
                val ni = page.next.toIntOrNull() ?: break
                if (ni == idx) break
                idx = ni
            }
            val comments = all.map { shuqiCommentItem(it, paragraphIndex) }
            Result(
                ok = comments.isNotEmpty(),
                site = "书旗",
                message = if (comments.isEmpty()) "该段暂无书友评论" else "",
                total = if (para.count > 0) para.count else comments.size,
                loaded = comments.size,
                groups = if (comments.isEmpty()) emptyList() else listOf(
                    ParagraphGroup(paragraphIndex, comments.size, comments)
                ),
                chapterTitle = chapter.title,
                localBook = target.local,
                paragraphs = bodyParagraphs,
            )
        } catch (e: Exception) {
            Result(
                ok = false, site = "书旗",
                message = "书旗本章说获取失败：${e.localizedMessage ?: "网络异常"}",
                paragraphs = bodyParagraphs, localBook = target.local,
            )
        }
    }

    /** 整章七猫本章说（更多操作 → 本章说）：评论最多的前 12 段。 */
    private fun fetchQimao(
        target: QimaoTarget,
        chapter: BookChapter,
        chapterContent: String?,
    ): Result {
        val body = fanqieBodyParagraphs(chapter, splitParagraphs(chapterContent))
        return try {
            val bubbles = QimaoShuqiApi.qmBubbles(target.bookId, target.chapterId, target.chapterMd5)
            if (bubbles.isEmpty()) {
                return Result(
                    ok = false, site = "七猫", message = "本章暂无本章说",
                    paragraphs = body, localBook = target.local,
                )
            }
            val hits = bubbles.mapNotNull { (hash, cnt) ->
                val idx = body.indexOfFirst { QimaoShuqiApi.qmParagraphHash(it) == hash }
                if (idx < 0 || cnt <= 0) null else Triple(idx + 1, hash, cnt)
            }.sortedByDescending { it.third }.take(12)
            val groups = mutableListOf<ParagraphGroup>()
            hits.forEach { (pid, hash, cnt) ->
                val page = runCatching {
                    QimaoShuqiApi.qmComments(target.bookId, target.chapterId, hash)
                }.getOrNull() ?: return@forEach
                val comments = page.comments.map { qimaoCommentItem(it, pid) }
                if (comments.isNotEmpty()) groups.add(ParagraphGroup(pid, cnt, comments))
            }
            Result(
                ok = groups.isNotEmpty(),
                site = "七猫",
                message = if (groups.isEmpty()) "本章暂无本章说" else "",
                total = bubbles.values.sum(),
                loaded = groups.sumOf { it.comments.size },
                groups = groups,
                chapterTitle = chapter.title,
                localBook = target.local,
                paragraphs = body,
            )
        } catch (e: Exception) {
            Result(
                ok = false, site = "七猫",
                message = "七猫本章说获取失败：${e.localizedMessage ?: "网络异常"}",
                paragraphs = body, localBook = target.local,
            )
        }
    }

    /** 整章书旗本章说：评论最多的前 12 段。 */
    private fun fetchShuqi(
        target: ShuqiTarget,
        chapter: BookChapter,
        chapterContent: String?,
    ): Result {
        val body = fanqieBodyParagraphs(chapter, splitParagraphs(chapterContent))
        return try {
            val paras = sqParagraphs(target.bookId, target.chapterId)
            val hits = paras.filter { it.count > 0 && it.orderId in 1..body.size }
                .sortedByDescending { it.count }
                .take(12)
            if (hits.isEmpty()) {
                return Result(
                    ok = false, site = "书旗", message = "本章暂无本章说",
                    paragraphs = body, localBook = target.local,
                )
            }
            val groups = mutableListOf<ParagraphGroup>()
            hits.forEach { p ->
                val page = runCatching {
                    QimaoShuqiApi.sqComments(target.bookId, target.chapterId, p.paragraphId)
                }.getOrNull() ?: return@forEach
                val pid = p.orderId
                val comments = page.comments.map { shuqiCommentItem(it, pid) }
                if (comments.isNotEmpty()) groups.add(ParagraphGroup(pid, p.count, comments))
            }
            Result(
                ok = groups.isNotEmpty(),
                site = "书旗",
                message = if (groups.isEmpty()) "本章暂无本章说" else "",
                // 章节标题行（orderId 0）的评论不计入本章正文段评总数
                total = paras.filter { it.orderId >= 1 }.sumOf { maxOf(it.count, 0) },
                loaded = groups.sumOf { it.comments.size },
                groups = groups,
                chapterTitle = chapter.title,
                localBook = target.local,
                paragraphs = body,
            )
        } catch (e: Exception) {
            Result(
                ok = false, site = "书旗",
                message = "书旗本章说获取失败：${e.localizedMessage ?: "网络异常"}",
                paragraphs = body, localBook = target.local,
            )
        }
    }

    /** 起点搜书：解析 m.qidian.com/soushu/<kw>.html 的 pageData.bookInfo.records */
    private fun searchQidianBookId(bookName: String, author: String): String? {
        if (bookName.isBlank()) return null
        return runCatching {
            val keyword = URLEncoder.encode(bookName.trim(), "UTF-8")
            val req = Request.Builder()
                .url("https://m.qidian.com/soushu/$keyword.html")
                .header("User-Agent", UA_MOBILE)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Referer", "https://m.qidian.com/")
                .build()
            val html = client.newCall(req).execute().use { it.body?.string().orEmpty() }
            val match = PAGE_CONTEXT.find(html) ?: return null
            val root = JsonParser.parseString(match.groupValues[1]).asJsonObject
            val data = root.obj("pageContext")?.obj("pageProps")?.obj("pageData") ?: return null
            val records = data.obj("bookInfo")?.arr("records") ?: return null
            data class Candidate(val bid: String, val name: String, val author: String)
            val candidates = records.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val o = el.asJsonObject
                val bid = o.str("bid").ifBlank { o.str("bookId") }
                val name = o.str("bName").trim()
                if (bid.isBlank() || name.isBlank()) null
                else Candidate(bid, name, o.str("bAuth").trim())
            }
            val targetName = normalizeName(bookName)
            val targetAuthor = normalizeName(author)
            fun authorOk(c: Candidate) = targetAuthor.isBlank() || normalizeName(c.author) == targetAuthor
            candidates.firstOrNull { normalizeName(it.name) == targetName && authorOk(it) }?.bid
                ?: candidates.firstOrNull {
                    authorOk(it) && (normalizeName(it.name).contains(targetName) || targetName.contains(normalizeName(it.name)))
                }?.bid
        }.getOrNull()
    }

    private fun normalizeName(raw: String): String =
        raw.lowercase().replace(Regex("[\\s\\p{Z}\\p{P}\\p{S}]"), "")

    private fun normalizeTitle(raw: String): String =
        raw.lowercase().replace(Regex("[\\s\\p{Z}\\p{P}\\p{S}]"), "")

    // ---------------- 通用解析 ----------------

    /**
     * 把章节正文切成段落（用于给段评显示对应原文）。
     * 章节缓存多为纯文本（\r\n 分段），也有 HTML 源；按段落顺序保留 1:1 对应，
     * 不能先 collapse 空白，否则段落序号会全部错位。
     */
    fun splitParagraphs(content: String?): List<String> {
        if (content.isNullOrBlank()) return emptyList()
        val doc = runCatching { Jsoup.parse(content) }.getOrNull()
        val pList = doc?.select("p")?.map { it.text().trim() }.orEmpty()
        if (pList.isNotEmpty()) return pList
        val plain = if (content.contains("<")) {
            val withBreaks = content
                .replace(Regex("(?i)<br\\s*/?>"), "\n")
                .replace(Regex("(?i)</p\\s*>"), "\n")
            runCatching { Jsoup.parse(withBreaks).body().wholeText() }.getOrNull() ?: content
        } else {
            content
        }
        return plain.split(Regex("\\r?\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun formatTime(raw: String): String {
        if (raw.isBlank()) return ""
        val ms = raw.toLongOrNull() ?: return raw
        return runCatching {
            synchronized(DATE_FORMAT) { DATE_FORMAT.format(Date(ms)) }
        }.getOrDefault(raw)
    }

    private fun JsonObject.obj(key: String): JsonObject? {
        val el = get(key) ?: return null
        return if (el.isJsonObject) el.asJsonObject else null
    }

    private fun JsonObject.arr(key: String) =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: com.google.gson.JsonArray()

    private fun JsonObject.str(key: String): String {
        val el = get(key) ?: return ""
        return if (el.isJsonPrimitive) runCatching { el.asString }.getOrDefault("") else ""
    }

    private fun JsonObject.int(key: String): Int {
        val el = get(key) ?: return 0
        return if (el.isJsonPrimitive) runCatching { el.asInt }.getOrDefault(0) else 0
    }
}
