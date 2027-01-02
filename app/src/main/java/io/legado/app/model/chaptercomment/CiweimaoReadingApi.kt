package io.legado.app.model.chaptercomment

import android.content.Context
import android.util.Base64
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import splitties.init.appCtx
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * 刺猬猫（hbooker）App 端只读协议：登录后的本章说 / 段落间贴（tsukkomi）。
 *
 * 协议（逆向自 App 2.9.371，参考抓包逐条校验通过）：
 * - 表单字段：account / app_version / device_token(=字面 "ciweimao_") / login_token / rand_str / p + 业务参数
 * - 签名 p = Base64( HMAC-SHA256( key = CERT_MD5, data = "account=<quote_plus>&app_version=<ver>&rand_str=<rand>&signatures=<sig>" ) )
 *   其中 signatures = CERT_MD5 + "CkMxWNB666" + md5hex(app_version)（业务参数不参与签名）
 * - 响应为 Base64 密文，AES-256-CBC（key = SHA256(secret)，IV 全 0，PKCS7），新 secret 失败回退旧 secret。
 *
 * 账号 / 登录令牌只存本机 SharedPreferences（设置 → 其他设置 → 刺猬猫本章说账号 里手填），不写死在代码里。
 * 只调只读接口（目录 / 搜索 / 间贴统计 / 间贴列表 / 间贴回复），不发帖、不购买、不发弹幕。
 */
object CiweimaoReadingApi {

    private const val BASE = "https://app1.hbooker.com/"
    private const val CERT_MD5 = "a90f3731745f1c30ee77cb13fc00005a"
    private const val SIGN_MID = "CkMxWNB666"
    private const val APP_VER = "2.9.371"
    private const val SECRET_NEW = "sD6doAOcW7hm7iaeK6UlcdtAIWlZGlBr"
    private const val SECRET_OLD = "zG2nSeEfSHfvTCHy5LCcqtBbQehKNLXn"
    private const val UA = "Android  com.kuangxiangciweimao.novel.c  2.9.371, HUAWEI, BRA-AL00, 32, 12"
    private const val PREFS = "ciweimao_reading_v1"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_TOKEN = "login_token"
    private const val PAGE_SIZE = 100
    private const val CHAPTER_TTL_MS = 10 * 60 * 1000L

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val FORM = "application/x-www-form-urlencoded".toMediaType()

    private val prefs by lazy {
        appCtx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    class CiweimaoException(val code: String, message: String) : IOException(message)

    /** 配置的账号（书客号，如 书客8890747）。 */
    val account: String
        get() = prefs.getString(KEY_ACCOUNT, "").orEmpty()

    /** 配置的登录令牌 login_token（App 登录后抓包所得）。 */
    val loginToken: String
        get() = prefs.getString(KEY_TOKEN, "").orEmpty()

    fun isConfigured(): Boolean = account.isNotBlank() && loginToken.isNotBlank()

    fun saveConfig(account: String, token: String) {
        prefs.edit().putString(KEY_ACCOUNT, account.trim()).putString(KEY_TOKEN, token.trim()).apply()
    }

    fun clearConfig() {
        prefs.edit().remove(KEY_ACCOUNT).remove(KEY_TOKEN).apply()
    }

    // ---------------- 数据结构 ----------------

    data class Chapter(val id: String, val title: String)

    data class TsukkomiStat(val paragraphIndex: Int, val count: Int, val replyNum: Int)

    data class Tsukkomi(
        val id: String,
        val paragraphIndex: Int,
        val readerName: String,
        val avatar: String,
        val content: String,
        val likeCount: Int,
        val replyNum: Int,
        val ctime: String,
        val isAuthor: Boolean,
    )

    data class ParagraphComments(
        val total: Int,
        val paragraphContent: String,
        val items: List<Tsukkomi>,
    )

    data class Reply(
        val id: String,
        val readerName: String,
        val avatar: String,
        val content: String,
        val likeCount: Int,
        val ctime: String,
        val replyToName: String,
    )

    data class ReplyPageData(
        val ok: Boolean,
        val items: List<Reply> = emptyList(),
        val total: Int = 0,
        val isEnd: Boolean = true,
        val message: String = "",
    )

    // ---------------- URL 解析 ----------------

    /** 从书源地址识别刺猬猫 bookId（chapter-list/<id>、book/<id>、book_id=）。 */
    fun bookIdFromUrl(url: String): String? {
        if (!url.contains("ciweimao", ignoreCase = true) && !url.contains("hbooker", ignoreCase = true)) return null
        return Regex("""(?:chapter-list|book|book_list)/(\d{3,})""").find(url)?.groupValues?.get(1)
            ?: Regex("""[?&]book_id=(\d{3,})""").find(url)?.groupValues?.get(1)
    }

    /** 从章节地址识别刺猬猫 chapter_id。 */
    fun chapterIdFromUrl(url: String): String? {
        if (!url.contains("ciweimao", ignoreCase = true) && !url.contains("hbooker", ignoreCase = true)) return null
        return Regex("""/(?:chapter|read)/(\d{3,})""").find(url)?.groupValues?.get(1)
            ?: Regex("""[?&](?:chapter_id|chapterId)=(\d{3,})""").find(url)?.groupValues?.get(1)
    }

    // ---------------- 签名 / 加密 ----------------

    private fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format(Locale.US, "%02x", it) }

    /** Python urllib.parse.quote_plus(value, safe="") 等价实现。 */
    private fun quotePlus(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (b in text.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '.' || ch == '-' || ch == '~') {
                sb.append(ch)
            } else if (ch == ' ') {
                sb.append('+')
            } else {
                sb.append('%').append(String.format(Locale.US, "%02X", c))
            }
        }
        return sb.toString()
    }

    private fun makeRandStr(): String {
        val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        val r16 = (1..16).map { alphabet[Random.nextInt(alphabet.length)] }.joinToString("")
        val now = System.currentTimeMillis() / 1000
        val prefix = md5Hex(r16 + now).take(12)
        val sec = (now % 60).toInt()
        val min = ((now / 60) % 60).toInt()
        return String.format(Locale.US, "%s%02d%02d", prefix, sec, min)
    }

    private fun makeP(account: String, rand: String, ver: String = APP_VER): String {
        val acct = quotePlus(account)
        val sig = CERT_MD5 + SIGN_MID + md5Hex(ver)
        val preimage = "account=$acct&app_version=$ver&rand_str=$rand&signatures=$sig"
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(CERT_MD5.toByteArray(Charsets.US_ASCII), "HmacSHA256"))
        return Base64.encodeToString(mac.doFinal(preimage.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decrypt(raw: String): JsonObject {
        val text = raw.trim()
        if (text.startsWith("{")) {
            runCatching { return JsonParser.parseString(text).asJsonObject }
        }
        val bytes = try {
            Base64.decode(text, Base64.DEFAULT)
        } catch (e: Exception) {
            throw IOException("刺猬猫响应不是有效密文：${text.take(40)}")
        }
        for (secret in listOf(SECRET_NEW, SECRET_OLD)) {
            val key = MessageDigest.getInstance("SHA-256").digest(secret.toByteArray(Charsets.UTF_8))
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
            val plain = runCatching { cipher.doFinal(bytes) }.getOrNull() ?: continue
            val json = runCatching {
                JsonParser.parseString(String(plain, Charsets.UTF_8)).asJsonObject
            }.getOrNull() ?: continue
            return json
        }
        throw IOException("刺猬猫响应解密失败")
    }

    // ---------------- 请求 ----------------

    /**
     * 统一下单：表单 + 签名，返回已解密的 JSON（code=100000 才返回，否则抛 [CiweimaoException]）。
     * 阻塞调用，必须在 IO 线程里调。
     */
    fun post(path: String, params: Map<String, String> = emptyMap()): JsonObject {
        val acct = account
        val token = loginToken
        if (acct.isBlank() || token.isBlank()) {
            throw CiweimaoException("NO_LOGIN", "刺猬猫本章说需先填写登录令牌（设置 → 其他设置 → 刺猬猫本章说账号）")
        }
        val rand = makeRandStr()
        val p = makeP(acct, rand)
        val sb = StringBuilder()
        fun field(k: String, v: String) {
            if (sb.isNotEmpty()) sb.append('&')
            sb.append(quotePlus(k)).append('=').append(quotePlus(v))
        }
        field("app_version", APP_VER)
        field("device_token", "ciweimao_")
        field("rand_str", rand)
        field("account", acct)
        field("login_token", token)
        field("p", p)
        params.forEach { (k, v) -> field(k, v) }
        val req = Request.Builder()
            .url(BASE + path)
            .header("User-Agent", UA)
            .header("charsets", "utf-8")
            .header("Accept", "*/*")
            .post(sb.toString().toRequestBody(FORM))
            .build()
        val raw = client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("刺猬猫接口 HTTP ${resp.code}")
            body
        }
        if (raw.isBlank()) throw IOException("刺猬猫接口返回为空")
        val root = decrypt(raw)
        val code = root.str("code")
        if (code != "100000") {
            val tip = root.str("tip").ifBlank { "" }
            val msg = when (code) {
                "200100" -> "刺猬猫登录状态已过期（$code），请在设置里重新填写登录令牌"
                "320002" -> "刺猬猫签名校验失败（$code）${if (tip.isNotBlank()) "：$tip" else ""}"
                "200001" -> "刺猬猫接口缺少参数（$code）${if (tip.isNotBlank()) "：$tip" else ""}"
                else -> "刺猬猫接口错误（$code）${if (tip.isNotBlank()) "：$tip" else ""}"
            }
            throw CiweimaoException(code, msg)
        }
        return root
    }

    // ---------------- 目录 / 搜书 ----------------

    private val chapterCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Chapter>>>()

    /** 整本目录（分卷 → 章节），10 分钟内缓存。 */
    fun chapterList(bookId: String): List<Chapter> {
        chapterCache[bookId]?.let { (at, list) ->
            if (System.currentTimeMillis() - at < CHAPTER_TTL_MS) return list
        }
        val out = ArrayList<Chapter>()
        val divRoot = post("book/get_division_list", mapOf("book_id" to bookId))
        val divs = divRoot.obj("data")?.arr("division_list") ?: return emptyList()
        val ordered = divs.filter { it.isJsonObject }
            .map { it.asJsonObject }
            .sortedBy { it.int("division_index") }
        for (d in ordered) {
            val did = d.str("division_id")
            if (did.isBlank()) continue
            val root = runCatching {
                post(
                    "chapter/get_updated_chapter_by_division_id",
                    mapOf("division_id" to did, "last_update_time" to "0")
                )
            }.getOrNull() ?: continue
            root.obj("data")?.arr("chapter_list")?.forEach { el ->
                if (!el.isJsonObject) return@forEach
                val o = el.asJsonObject
                val cid = o.str("chapter_id")
                if (cid.isBlank()) return@forEach
                if (o.str("is_valid") == "0") return@forEach
                out.add(Chapter(cid, o.str("chapter_title")))
            }
        }
        if (out.isNotEmpty()) {
            if (chapterCache.size >= 20) chapterCache.clear()
            chapterCache[bookId] = System.currentTimeMillis() to out
        }
        return out
    }

    /** 按书名 + 作者在刺猬猫搜书匹配 bookId（书城过滤搜索接口）。 */
    fun searchBookId(bookName: String, author: String): String? {
        if (bookName.isBlank() || !isConfigured()) return null
        return runCatching {
            val root = post(
                "bookcity/get_filter_search_book_list",
                mapOf(
                    "count" to "10",
                    "page" to "0",
                    "category_index" to "0",
                    "key" to bookName.trim(),
                    "is_paid" to "",
                    "up_status" to "",
                    "filter_word" to "",
                    "tags" to "[]",
                    "use_daguan" to "0",
                    "filter_uptime" to "",
                    "order" to "",
                )
            )
            val arr = root.obj("data")?.arr("book_list") ?: return null
            data class Candidate(val bid: String, val name: String, val author: String)
            val candidates = arr.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val o = el.asJsonObject
                val bid = o.str("book_id")
                val name = o.str("book_name").trim()
                if (bid.isBlank() || name.isBlank()) null
                else Candidate(bid, name, o.str("author_name").trim())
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

    // ---------------- 间贴（段评） ----------------

    /** 本章各段间贴数（paragraph_index：0 是标题、1 起是正文段）。无数据返回空表。 */
    fun paragraphStats(chapterId: String): List<TsukkomiStat> {
        if (!isConfigured() || chapterId.isBlank()) return emptyList()
        val root = post("chapter/get_tsukkomi_num", mapOf("chapter_id" to chapterId))
        val arr = root.obj("data")?.arr("tsukkomi_num_info") ?: return emptyList()
        return arr.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val o = el.asJsonObject
            val idx = o.int("paragraph_index")
            val num = o.int("tsukkomi_num")
            TsukkomiStat(idx, num, o.int("reply_num"))
        }
    }

    /** 某一段的间贴列表（page 从 0 起，每页 100 条）。 */
    fun paragraphComments(chapterId: String, paragraphIndex: Int, page: Int = 0): ParagraphComments {
        val root = post(
            "chapter/get_paragraph_tsukkomi_list_new",
            mapOf(
                "count" to PAGE_SIZE.toString(),
                "chapter_id" to chapterId,
                "paragraph_index" to paragraphIndex.toString(),
                "page" to page.toString(),
            )
        )
        val data = root.obj("data")
        val info = data?.obj("paragraph_info")
        val total = info?.int("paragraph_tsukkomi_amount") ?: 0
        val content = info?.str("paragraph_content").orEmpty()
        val items = data?.arr("tsukkomi_list")?.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            parseTsukkomi(el.asJsonObject)
        }.orEmpty()
        return ParagraphComments(total, content, items)
    }

    private fun parseTsukkomi(o: JsonObject): Tsukkomi? {
        val content = o.str("tsukkomi_content").trim()
        if (content.isEmpty()) return null
        val ri = o.obj("reader_info")
        return Tsukkomi(
            id = o.str("tsukkomi_id"),
            paragraphIndex = o.int("paragraph_index"),
            readerName = ri?.str("reader_name").orEmpty(),
            avatar = ri?.str("avatar_thumb_url").orEmpty().ifBlank { ri?.str("avatar_url").orEmpty() },
            content = content,
            likeCount = o.int("like_amount"),
            replyNum = o.int("reply_num"),
            ctime = o.str("ctime"),
            isAuthor = ri?.str("is_author") == "1",
        )
    }

    /**
     * 某条间贴的楼中楼回复（page 从 0 起，每页 12 条）。
     * 平台几乎无公开样本，字段按 App 命名兼容多种数组键 / 内容键解析。
     */
    fun paragraphReplies(tsukkomiId: String, page: Int = 0, count: Int = 12): ReplyPageData {
        if (!isConfigured() || tsukkomiId.isBlank()) {
            return ReplyPageData(ok = false, isEnd = true, message = "未配置刺猬猫登录")
        }
        return runCatching {
            val root = post(
                "chapter/get_paragraph_tsukkomi_reply_list",
                mapOf(
                    "count" to count.toString(),
                    "page" to page.toString(),
                    "tsukkomi_id" to tsukkomiId,
                )
            )
            val data = root.obj("data")
            val arr = listOf("tsukkomi_reply_list", "reply_list", "tsukkomi_list", "list")
                .firstNotNullOfOrNull { key ->
                    val a = data?.arr(key) ?: return@firstNotNullOfOrNull null
                    if (a.size() > 0) a else null
                } ?: com.google.gson.JsonArray()
            val items = arr.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val o = el.asJsonObject
                val ri = o.obj("reader_info")
                val content = o.str("tsukkomi_reply_content")
                    .ifBlank { o.str("reply_content") }
                    .ifBlank { o.str("tsukkomi_content") }
                    .ifBlank { o.str("content") }
                    .trim()
                if (content.isEmpty()) return@mapNotNull null
                val replyTo = o.str("reader_name2").ifBlank {
                    if (o.int("for_tsukkomi_reply_id") > 0) o.str("for_reader_name") else ""
                }
                Reply(
                    id = o.str("tsukkomi_reply_id").ifBlank { o.str("reply_id") },
                    readerName = ri?.str("reader_name").orEmpty().ifBlank { o.str("reader_name") },
                    avatar = ri?.str("avatar_thumb_url").orEmpty()
                        .ifBlank { ri?.str("avatar_url").orEmpty() },
                    content = content,
                    likeCount = o.int("like_amount"),
                    ctime = o.str("ctime"),
                    replyToName = replyTo,
                )
            }
            val total = data?.int("total_num")?.takeIf { it > 0 }
                ?: data?.int("total")?.takeIf { it > 0 }
                ?: items.size
            val end = data?.str("is_end") == "1" || data?.str("is_end") == "true" ||
                data?.int("is_end") == 1 || items.isEmpty() || arr.size() < count
            ReplyPageData(ok = true, items = items, total = total, isEnd = end)
        }.getOrElse { e ->
            ReplyPageData(ok = false, isEnd = true, message = e.localizedMessage ?: "回复获取失败")
        }
    }

    // ---------------- JSON / 文本工具 ----------------

    private fun normalizeName(raw: String): String =
        raw.lowercase().replace(Regex("[\\s\\p{Z}\\p{P}\\p{S}]"), "")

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
