package io.legado.app.model.chaptercomment

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 七猫 / 书旗 段评（本章说）接口（只读，匿名可读）。
 *
 * 两家的接口都靠 MD5 加盐签名（协议细节参考公开书源逆向结果，接口可能随官方调整，失败上层自动回退）：
 *  - 七猫：sign = md5(按 key 升序拼接 k=v + "d3dGiJc651gSQ8w1")；
 *          段落气泡 p = md5(段落正文).take(8)，所以直接用本地段落的 hash 就能对上，不依赖分段序号。
 *  - 书旗：walden 签名 = md5(按 key 升序拼接 v + key)，ocean h5 网关签名 = md5(k=urlencode(v)&... + "&skey=" + key)；
 *          段评段落表 orderId 0 = 章节标题行，orderId k(>=1) = 正文第 k 段（bodyParagraphs[k-1]）。
 */
object QimaoShuqiApi {

    data class Book(val id: String, val title: String, val author: String, val altTitle: String = "")

    data class Chapter(val id: String, val title: String, val md5: String = "")

    data class Comment(
        val id: String,
        val nick: String,
        val avatar: String,
        val content: String,
        val image: String,
        val likeCount: Int,
        val time: String,
        val replyCount: Int,
        val replyTo: String = "",
    )

    data class CommentPage(val comments: List<Comment>, val next: String = "", val total: Int = 0)

    /** 书旗段评落点：orderId 1 起对应正文第 N 段（0 为章节标题行），paragraphId 是接口给的段 ID。 */
    data class Paragraph(val orderId: Int, val paragraphId: String, val count: Int)

    private const val UA_MOBILE = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val FORM = "application/x-www-form-urlencoded".toMediaType()
    private val DATE_MMDD = SimpleDateFormat("MM-dd", Locale.CHINA)

    // ------------------------------------------------------------------ 通用工具

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    /** 对齐 JS encodeURIComponent + 空格变 +（书旗 ocean 签名用）。 */
    private fun encPlus(v: String): String = URLEncoder.encode(v, "UTF-8").replace("%20", "+")

    private fun normalize(s: String): String =
        s.lowercase().replace(Regex("[\\s\\p{Z}\\p{P}\\p{S}]"), "")

    private fun stripHtml(s: String): String = s.replace(Regex("<[^>]+>"), "").trim()

    private fun log(msg: String) {
        runCatching { android.util.Log.d("WBCC", msg) }
    }

    private fun httpGet(url: String, headers: Map<String, String>): String {
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) error("HTTP ${r.code}")
            return body
        }
    }

    private fun httpPost(url: String, body: String, headers: Map<String, String>): String {
        val b = Request.Builder().url(url).post(body.toRequestBody(FORM))
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) error("HTTP ${r.code}")
            return text
        }
    }

    /**
     * 书旗 ocean 网关专用 POST：走 HttpURLConnection（HTTP/1.1，和原书源 jsoup 通道同一底层）。
     * 实测 OkHttp 发同样字节的请求会被网关返回 success 但 paragraphList 为空的降级模板；换栈后正常。
     */
    private fun httpPostConn(url: String, body: String, headers: Map<String, String>): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10000
            readTimeout = 15000
            instanceFollowRedirects = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            log("POSTC ${url.take(110)} -> $code len=${text.length}")
            if (code !in 200..299) error("HTTP $code")
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun JsonObject.obj(key: String) = get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.arr(key: String): JsonArray = get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()

    private fun JsonObject.str(key: String): String {
        val el = get(key) ?: return ""
        return if (el.isJsonPrimitive) runCatching { el.asString }.getOrDefault("") else ""
    }

    // ------------------------------------------------------------------ 七猫

    private const val QM_KEY = "d3dGiJc651gSQ8w1"

    /** 七猫 App 端固定请求头（公开书源抓包结果，匿名可用；qm-params 是设备指纹串）。 */
    private const val QM_PARAMS =
        "cL75OzT7pKGWG2x14qJQm3GjGzDzGTZ50KGjGzDjmqR7uKU1pKGWG5GjGzk2uz2Tp3U1pKGWG5GjGzk2uz2TpRJwpC7TpqYMGTZ50KGjGz2Qpq-5C5GrDTxEDT4wDhIe0TKUpn45yK7Q4q05C5G5yK7QBlk2BKGWG-U7Gn45yK7D4q2-GTZ5G5w5BlT1pKU7BLUT4qDZp3GWG5GjGSsZBlY2yqn2uzRjGTZ505GjGSD2OED1BlrQmqI5C5GwG5w5OlJUOzD2uq2-GTZ50KGjGSDM4Ck14UJe4lJLp3GWGT95yK7ecC0QuzRLGTZ50e95yK7Uuq2-GTZ54hT50z0epnk2Dq4l0nOnCnGY0e9M0hfL4hD5DN0Upn45yK7EBNGQmqU2m3GWGTKl0hOlDT9UDn0LCnR-D5GjGSuj45UUmqI5C5G56I=="

    private fun qmHeaders(): Map<String, String> = mapOf(
        "channel" to "unknown",
        "app-version" to "81200",
        "application-id" to "com.kmxs.reader",
        "platform" to "android",
        "reg" to "0",
        "is-white" to "0",
        "net-env" to "4",
        "User-Agent" to "okhttp/4.9.0",
        "qm-params" to QM_PARAMS,
        "sign" to "bee23b056be4ca0040df33fadc265927",
        "no-permiss" to "0",
    )

    /** 七猫签名：按 key 升序拼接 k=v（无分隔符）+ key 盐 → md5。 */
    private fun qmSign(params: Map<String, String>): String {
        val sb = StringBuilder()
        params.keys.sorted().forEach { k -> sb.append(k).append('=').append(params[k].orEmpty()) }
        sb.append(QM_KEY)
        return md5(sb.toString())
    }

    private fun qmUrl(base: String, params: Map<String, String>): String {
        val p = LinkedHashMap(params)
        p["sign"] = qmSign(params)
        return base + "?" + p.entries.joinToString("&") { "${it.key}=${enc(it.value)}" }
    }

    /** 七猫段落 hash：md5(trim(段落正文)).take(8)，与气泡里的 p 字段一致。 */
    fun qmParagraphHash(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return ""
        return md5(t).substring(0, 8)
    }

    private fun matchBook(candidates: List<Book>, bookName: String, author: String): Book? {
        if (candidates.isEmpty()) return null
        val targetName = normalize(bookName)
        val targetAuthor = normalize(author)
        fun authorOk(b: Book) = targetAuthor.isBlank() || normalize(b.author) == targetAuthor
        fun titleOk(b: Book) = normalize(b.title) == targetName || (b.altTitle.isNotBlank() && normalize(b.altTitle) == targetName)
        return candidates.firstOrNull { titleOk(it) && authorOk(it) }
            ?: candidates.firstOrNull { authorOk(it) && normalize(it.title).let { t -> t.isNotEmpty() && targetName.isNotEmpty() && (t.contains(targetName) || targetName.contains(t)) } }
            ?: candidates.firstOrNull { titleOk(it) }
    }

    /** 七猫搜书：书名 + 作者匹配（搜 2 页）。 */
    fun qmSearch(bookName: String, author: String): Book? {
        if (bookName.isBlank()) return null
        val all = ArrayList<Book>()
        for (page in 1..2) {
            val url = qmUrl(
                "https://api-bc.wtzw.com/api/v5/search/words",
                mapOf("gender" to "3", "imei_ip" to "2937357107", "page" to page.toString(), "wd" to bookName.trim()),
            )
            val root = runCatching { JsonParser.parseString(httpGet(url, qmHeaders())).asJsonObject }.getOrNull() ?: break
            val arr = root.obj("data")?.arr("books") ?: break
            var count = 0
            arr.forEach { el ->
                if (!el.isJsonObject) return@forEach
                count++
                val o = el.asJsonObject
                val id = o.str("id")
                val title = stripHtml(o.str("title"))
                if (id.isNotBlank() && title.isNotBlank()) {
                    all.add(Book(id, title, o.str("author").trim(), stripHtml(o.str("original_title"))))
                }
            }
            if (count < 10) break
        }
        return matchBook(all, bookName, author)
    }

    /** 七猫目录。 */
    fun qmChapters(bookId: String): List<Chapter> {
        val url = qmUrl("https://xiaoshuo.wtzw.com/api/v1/chapter/chapter-list", mapOf("id" to bookId))
        val root = JsonParser.parseString(httpGet(url, qmHeaders())).asJsonObject
        val arr = root.obj("data")?.arr("chapter_lists") ?: return emptyList()
        val list = ArrayList<Chapter>()
        arr.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val o = el.asJsonObject
            val id = o.str("id")
            if (id.isNotBlank()) list.add(Chapter(id, o.str("title"), o.str("content_md5")))
        }
        return list
    }

    /**
     * 七猫段评气泡：返回 段落 hash → 评论数。
     * body: book_id=..&chapters=[{"chapter_id":"..","chapter_md5":".."}]&sign=..（sign 对未 URL 编码的原值算）
     */
    fun qmBubbles(bookId: String, chapterId: String, chapterMd5: String): Map<String, Int> {
        val chapters = "[{\"chapter_id\":\"$chapterId\",\"chapter_md5\":\"$chapterMd5\"}]"
        val sign = qmSign(mapOf("book_id" to bookId, "chapters" to chapters))
        val body = "book_id=${enc(bookId)}&chapters=${enc(chapters)}&sign=$sign"
        val headers = qmHeaders() + ("Content-Type" to "application/x-www-form-urlencoded")
        val text = httpPost("https://api-cmnt.wtzw.com/api/v1/paragraph/bubbles", body, headers)
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return emptyMap()
        val chaptersArr = root.obj("data")?.arr("chapters") ?: return emptyMap()
        var bubbles: JsonArray? = null
        for (el in chaptersArr) {
            if (el.isJsonObject) {
                bubbles = el.asJsonObject.arr("bubbles")
                break
            }
        }
        val out = HashMap<String, Int>()
        bubbles?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val o = el.asJsonObject
            val p = o.str("p")
            val c = o.str("c").toIntOrNull() ?: 0
            if (p.isNotEmpty() && c > 0) out[p] = c
        }
        return out
    }

    /** 七猫某段评论列表（一页，next 为下一页游标，空表示没有更多）。 */
    fun qmComments(bookId: String, chapterId: String, paragraphHash: String, nextId: String = ""): CommentPage {
        val params = LinkedHashMap<String, String>()
        params["book_id"] = bookId
        params["chapter_id"] = chapterId
        params["paragraph_id"] = paragraphHash
        if (nextId.isNotBlank()) params["next_id"] = nextId
        val url = qmUrl("https://api-cmnt.wtzw.com/api/v1/paragraph/list", params)
        val root = JsonParser.parseString(httpGet(url, qmHeaders())).asJsonObject
        val d = root.obj("data") ?: return CommentPage(emptyList())
        val list = d.arr("comment_list")
        val out = ArrayList<Comment>()
        list.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val o = el.asJsonObject
            val u = o.obj("user_info")
            val pic = o.obj("pic_info")
            val img = pic?.str("url_s").orEmpty().ifBlank { pic?.str("url_orig").orEmpty() }
            out.add(
                Comment(
                    id = o.str("comment_id"),
                    nick = u?.str("nickname").orEmpty().trim().ifBlank { "书友" },
                    avatar = u?.str("avatar").orEmpty(),
                    content = o.str("content").trim(),
                    image = img,
                    likeCount = o.str("like_count").toIntOrNull() ?: 0,
                    time = qmTime(o.str("comment_time")),
                    replyCount = o.str("reply_count").toIntOrNull() ?: 0,
                )
            )
        }
        val next = d.str("next_id").let { if (it == "0") "" else it }
        return CommentPage(out, next, d.str("comment_count").toIntOrNull() ?: out.size)
    }

    private val YM = Regex("""(\d{4}-\d{2}(?:-\d{2})?)""")

    private fun qmTime(raw: String): String {
        val m = YM.find(raw) ?: return raw.trim()
        return m.groupValues[1]
    }

    // ------------------------------------------------------------------ 书旗

    private const val SQ_WKEY = "37e81a9d8f02596e1b895d07c171d5c9"
    private const val SQ_OKEY = "eefc4798f28ea41622487ad80ef7e81c"
    private const val SQ_WALDEN = "https://content.shuqireader.com"
    private const val SQ_OCEAN = "https://ocean.shuqireader.com"
    private const val SQ_UID = "8000000"
    private const val SQ_FP =
        "imei=865432109876543&sn=SQSN001&tk=&imei_md5=e0c8d1908d2d0e9fe1a4d65a3bda79d4&oaid=&androidid=abc123def456&brand=xiaomi&model=MI%208&os_ver=29&app_ver=12.4.6.12461&chid=10001&ver_code=12461&net=wifi&width=1080&height=1920&density=3.0&sqUniqDeviceId=YW5kcm9pZGFiYzEyM2RlZjQ1Ng%3D%3D"

    /** 书旗段评候选设备身份（某个 uid 被风控时换下一个重试，顺序同公开书源）。 */
    private val SQ_ATTEMPTS = listOf(
        Triple(SQ_UID, SQ_OCEAN, false),
        Triple("8281401324", SQ_OCEAN, false),
        Triple("8281401324", SQ_OCEAN, true),
        Triple("6854498702", SQ_OCEAN, false),
        Triple("6854498702", "https://ocean.sqreader.com", false),
    )

    private fun sqSignA(params: Map<String, String>, key: String): String {
        val sb = StringBuilder()
        params.keys.sorted().forEach { sb.append(params[it].orEmpty()) }
        sb.append(key)
        return md5(sb.toString())
    }

    private fun sqSignB(params: Map<String, String>, key: String): String {
        val sb = StringBuilder()
        params.keys.sorted().forEach { k ->
            if (sb.isNotEmpty()) sb.append('&')
            sb.append(k).append('=').append(encPlus(params[k].orEmpty()))
        }
        sb.append("&skey=").append(key)
        return md5(sb.toString())
    }

    private fun sqQs(o: Map<String, String>): String =
        o.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }

    private fun sqWaldenBody(bookId: String): String {
        val ts = (System.currentTimeMillis() / 1000).toString()
        val p = linkedMapOf("bookId" to bookId, "user_id" to SQ_UID, "timestamp" to ts)
        p["sign"] = sqSignA(p, SQ_WKEY)
        p["platform"] = "0"
        return sqQs(p)
    }

    /** 书旗搜书：神马搜索通道（sign = md5(ts + "undefined")），结果 aladdin 为最匹配项。 */
    fun sqSearch(bookName: String, author: String): Book? {
        if (bookName.isBlank()) return null
        val ts = (System.currentTimeMillis() / 1000).toString()
        val qs = "do=is_search&q=${enc(bookName.trim())}&platform=3&p=1&filterMigu=1&ver=&page=1&size=15" +
            "&timestamp=$ts&sign=${md5(ts + "undefined")}"
        val text = httpGet("https://read.xiaoshuo1-sm.com/novel/i.php?$qs", mapOf("User-Agent" to UA_MOBILE))
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return null
        val cands = ArrayList<Book>()
        root.obj("aladdin")?.let { a ->
            val bid = a.str("bid")
            val title = stripHtml(a.str("title"))
            if (bid.isNotBlank() && title.isNotBlank()) cands.add(Book(bid, title, a.str("author").trim()))
        }
        root.arr("data").forEach { el ->
            if (!el.isJsonObject) return@forEach
            val o = el.asJsonObject
            val bid = o.str("bid")
            val title = stripHtml(o.str("title"))
            if (bid.isNotBlank() && title.isNotBlank()) cands.add(Book(bid, title, o.str("author").trim()))
        }
        // aladdin 是平台第一条推荐的精确匹配项，排在最前去比书名 + 作者
        val picked = matchBook(cands, bookName, author)
        log("sqSearch q=$bookName cands=${cands.take(4).joinToString("|") { "${it.id}:${it.title}:${it.author}" }} picked=${picked?.id}:${picked?.title}:${picked?.author}")
        return picked
    }

    /** 书旗目录（walden chapterlist）。 */
    fun sqChapters(bookId: String): List<Chapter> {
        val text = httpPost(
            "$SQ_WALDEN/openapi/book/chapterlist",
            sqWaldenBody(bookId),
            mapOf("User-Agent" to UA_MOBILE, "Content-Type" to "application/x-www-form-urlencoded"),
        )
        val root = JsonParser.parseString(text).asJsonObject
        val d = root.obj("data") ?: return emptyList()
        val arr = d.arr("chapterList").takeIf { it.size() > 0 } ?: d.arr("chapterlist")
        val out = ArrayList<Chapter>()
        arr.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val v = el.asJsonObject
            val cid = v.str("chapterId")
            if (cid.isNotBlank()) {
                out.add(Chapter(cid, v.str("chapterName")))
            } else {
                v.arr("volumeList").forEach { c ->
                    if (c.isJsonObject) {
                        val o = c.asJsonObject
                        val id = o.str("chapterId")
                        if (id.isNotBlank()) out.add(Chapter(id, o.str("chapterName")))
                    }
                }
            }
        }
        log("sqChapters book=$bookId count=${out.size}")
        return out
    }

    private fun sqOcean(path: String, fields: Map<String, String>, uid: String, host: String): String {
        val p = LinkedHashMap<String, String>()
        p["userId"] = uid
        p["sqSv"] = "1.0"
        p["timestamp"] = (System.currentTimeMillis() / 1000).toString()
        p["platform"] = "0"
        p.putAll(fields)
        p["sign"] = sqSignB(p, SQ_OKEY)
        p["key"] = "sq_h5_gateway"
        p["_public"] = SQ_FP
        val body = sqQs(p)
        return httpPostConn(
            "$host$path", body,
            mapOf(
                "User-Agent" to UA_MOBILE,
                "Content-Type" to "application/x-www-form-urlencoded",
                "Accept" to "*/*",
            ),
        )
    }

    /** 书旗段评段落表：orderId（1 起正文段，0 为标题行）+ 段 ID + 评论数。 */
    fun sqParagraphs(bookId: String, chapterId: String): List<Paragraph> {
        var lastErr: Exception? = null
        for ((uid, host, _) in SQ_ATTEMPTS) {
            try {
                val text = sqOcean(
                    "/api/route/reader/renderExt",
                    mapOf("bookId" to bookId, "chapterId" to chapterId, "subApi" to "bookChapterExtInfo"),
                    uid, host,
                )
                val root = JsonParser.parseString(text).asJsonObject
                val d = root.obj("data")
                if (d == null) {
                    log("sqParagraphs uid=$uid host=$host no data: ${text.take(160)}")
                    continue
                }
                val arr = d.obj("bookChapterExtInfo")?.arr("paragraphList")?.takeIf { it.size() > 0 }
                    ?: d.arr("paragraphList").takeIf { it.size() > 0 }
                if (arr == null) {
                    log("sqParagraphs uid=$uid host=$host no paragraphList: ${text.take(160)}")
                    continue
                }
                val out = ArrayList<Paragraph>()
                arr.forEach { el ->
                    if (!el.isJsonObject) return@forEach
                    val o = el.asJsonObject
                    val order = o.str("orderId").toIntOrNull() ?: -1
                    val pid = o.str("paragraphId")
                    val count = o.str("commentCount").toIntOrNull() ?: 0
                    if (order >= 0 && pid.isNotBlank()) out.add(Paragraph(order, pid, count))
                }
                log("sqParagraphs uid=$uid host=$host got=${out.size} withC=${out.count { it.count > 0 }}")
                if (out.isNotEmpty()) return out
            } catch (e: Exception) {
                log("sqParagraphs uid=$uid host=$host err=${e.localizedMessage}")
                lastErr = e
            }
        }
        if (lastErr != null && Thread.currentThread().isInterrupted.not()) {
            // 全部通道都失败：把错误抛给上层（上层会当作本条暂无数据，不影响其他书源）
            throw lastErr
        }
        return emptyList()
    }

    /** 书旗某段评论列表（size=50，通常一页就够）。 */
    fun sqComments(bookId: String, chapterId: String, paragraphId: String, itemIndex: Int = 0): CommentPage {
        val fields = linkedMapOf(
            "bookId" to bookId,
            "chapterId" to chapterId,
            "paragraphId" to paragraphId,
            "itemIndex" to itemIndex.toString(),
            "size" to "50",
            "sort" to "1",
            "type" to "1",
            "filterCommentIds" to "",
        )
        var lastErr: Exception? = null
        for ((uid, host, _) in SQ_ATTEMPTS) {
            try {
                val text = sqOcean("/api/interact/comment/chapter/list", fields, uid, host)
                val root = JsonParser.parseString(text).asJsonObject
                val d = root.obj("data") ?: continue
                val list = d.arr("commentList")
                val out = ArrayList<Comment>()
                list.forEach { el ->
                    if (!el.isJsonObject) return@forEach
                    val o = el.asJsonObject
                    val meme = o.obj("memeInfo")
                    val img = meme?.str("imgUrl").orEmpty().ifBlank { meme?.str("url").orEmpty() }.ifBlank { meme?.str("iconUrl").orEmpty() }
                    val rawText = o.str("text").trim()
                    val content = sqFaces(rawText).ifBlank { if (img.isNotBlank()) "[图片]" else "[表情]" }
                    out.add(
                        Comment(
                            id = o.str("mid"),
                            nick = o.str("nickname").trim().ifBlank { "书友" },
                            avatar = o.str("userPhoto"),
                            content = content,
                            image = img,
                            likeCount = o.str("likes").toIntOrNull() ?: 0,
                            time = sqTime(o.str("pubTime")),
                            replyCount = o.str("replyNum").toIntOrNull() ?: 0,
                            replyTo = o.str("repliedUserNickname").trim(),
                        )
                    )
                }
                val hasMore = d.get("hasMore")?.let { runCatching { it.asBoolean }.getOrDefault(false) } ?: false
                val next = if (hasMore) d.str("nextItemIndex") else ""
                return CommentPage(out, next, out.size)
            } catch (e: Exception) {
                lastErr = e
            }
        }
        if (lastErr != null) throw lastErr
        return CommentPage(emptyList())
    }

    /** 书旗评论里的方括号表情码（如 [微笑] [赞] [捂脸]）转成 emoji；未收录的原样保留。 */
    private fun sqFaces(text: String): String {
        if (!text.contains('[')) return text
        var out = text
        SQ_FACES.forEach { (code, emoji) -> out = out.replace(code, emoji) }
        return out
    }

    private val SQ_FACES: Map<String, String> = mapOf(
        "[微笑]" to "😊", "[笑]" to "😄", "[大笑]" to "😂", "[偷笑]" to "🤭", "[捂脸]" to "🤦",
        "[笑哭]" to "😂", "[呲牙]" to "😁", "[酷]" to "😎", "[得意]" to "😏", "[害羞]" to "😳",
        "[尴尬]" to "😅", "[流泪]" to "😢", "[大哭]" to "😭", "[泪]" to "😭", "[生气]" to "😠",
        "[怒]" to "😡", "[白眼]" to "🙄", "[思考]" to "🤔", "[惊]" to "😱", "[惊讶]" to "😲",
        "[晕]" to "😵", "[睡]" to "😴", "[困]" to "😪", "[汗]" to "😅", "[呵呵]" to "😅",
        "[赞]" to "👍", "[点赞]" to "👍", "[鼓掌]" to "👏", "[握手]" to "🤝", "[爱心]" to "❤️",
        "[心]" to "❤️", "[玫瑰]" to "🌹", "[礼物]" to "🎁", "[钱]" to "💰", "[咖啡]" to "☕",
        "[啤酒]" to "🍺", "[加油]" to "💪", "[抱拳]" to "🙏", "[祈祷]" to "🙏", "[ok]" to "👌",
        "[OK]" to "👌", "[胜利]" to "✌️", "[弱]" to "👎", "[吐]" to "🤮", "[疑问]" to "❓",
        "[问号]" to "❓", "[感叹]" to "❗", "[星星]" to "⭐", "[太阳]" to "☀️", "[月亮]" to "🌙",
        "[狗头]" to "🐶", "[doge]" to "🐶", "[滑稽]" to "😏", "[狗]" to "🐶", "[猫]" to "🐱",
    )

    private fun sqTime(raw: String): String {
        val ms = raw.toLongOrNull() ?: return raw.trim()
        return runCatching { synchronized(DATE_MMDD) { DATE_MMDD.format(Date(ms)) } }.getOrDefault(raw)
    }
}
