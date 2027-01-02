package io.legado.app.model.chaptercomment

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import splitties.init.appCtx
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * 番茄小说 App 端 reading / commentapi 协议（只读：段评统计 + 段评列表 + 章节正文）。
 *
 * 匿名即可读取：首次运行向 log.snssdk.com 注册本机设备身份（device_id / install_id）并持久化，
 * 之后每个请求带 X-Khronos / X-Ladon / X-Helios / X-Argus 签名。签名算法移植自公开项目
 * fanqie.koplugin（Python 参考实现 fq_sign_reference.py，crypto 部分已用固定向量逐项核对）。
 * 风控较严：所有签名请求串行 + 间隔 ≥ 1s，不做批量并发。
 */
object FanqieReadingApi {

    private const val AID = 1967
    private const val LADON_AID = 3019L
    private const val LICENSE_ID = 1611921764L
    private const val SDK_VERSION_STR = "v04.04.05-ov-android"
    private const val SDK_VERSION = 134744640
    private const val SIMON_Z = 0x3DC94C3A046D678BL
    private const val HOST = "api5-normal-sinfonlinec.fqnovel.com"
    private const val PREFS = "fanqie_reading_v1"

    private val SIGN_KEY = hex("ac1adaae95a7af94a5114ab3b3a97dd80050aa0a39314c40528caec95256c28c")
    private val INNER_SALT = byteArrayOf(0xF2.toByte(), 0x81.toByte(), 0x61, 0x6F)

    private val QUERY_ORDER = listOf(
        "iid", "device_id", "ac", "channel", "aid", "app_name", "version_code",
        "version_name", "device_platform", "os", "ssmix", "device_type", "device_brand",
        "language", "os_api", "os_version", "manifest_version_code", "resolution",
        "dpi", "update_version_code", "_rticket", "host_abi", "cdid", "openudid",
        "item_ids", "key_register_ts", "book_id", "req_type",
    )

    data class Device(
        val channel: String,
        val versionCode: String,
        val versionName: String,
        val deviceType: String,
        val deviceBrand: String,
        val language: String,
        val osApi: String,
        val osVersion: String,
        val resolution: String,
        val dpi: String,
        val hostAbi: String,
        val romVersion: String,
        val cdid: String,
        val openudid: String,
        val clientudid: String,
        val deviceId: String,
        val installId: String,
    )

    data class FanqieComment(
        val id: String,
        val nickName: String,
        val avatar: String,
        val content: String,
        val likeCount: Int,
        val timeSec: Long,
        val replyCount: Int,
        /** 段评 / 回复里的配图（content.image_data_list → image_data[].web_url） */
        val images: List<String> = emptyList(),
        /** 回复对象昵称（reply_to_user_info.base_info.user_name）；主楼为空 */
        val replyToName: String = "",
        /** 楼中楼预览（番茄 comment/list 不内嵌回复，恒空；展开时走 commentReplies） */
        val replies: List<FanqieComment> = emptyList(),
    )

    data class FanqiePage(
        val comments: List<FanqieComment>,
        val cursor: String,
        val hasMore: Boolean,
        val total: Int,
    )

    /** 段评回复一页（reply/list，cursor 翻页）。 */
    data class FanqieReplyPage(
        val ok: Boolean,
        val replies: List<FanqieComment>,
        val cursor: String,
        val hasMore: Boolean,
        val total: Int,
        val message: String = "",
    )

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val prefs by lazy {
        appCtx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    // ---------------------------------------------------------------- 设备身份

    @Synchronized
    fun device(): Device {
        prefs.getString("device", null)?.let { raw ->
            runCatching { parseDevice(JsonParser.parseString(raw).asJsonObject) }.getOrNull()?.let { return it }
        }
        return registerDevice()
    }

    private fun parseDevice(o: JsonObject): Device = Device(
        channel = o.str("channel"),
        versionCode = o.str("version_code"),
        versionName = o.str("version_name"),
        deviceType = o.str("device_type"),
        deviceBrand = o.str("device_brand"),
        language = o.str("language"),
        osApi = o.str("os_api"),
        osVersion = o.str("os_version"),
        resolution = o.str("resolution"),
        dpi = o.str("dpi"),
        hostAbi = o.str("host_abi"),
        romVersion = o.str("rom_version"),
        cdid = o.str("cdid"),
        openudid = o.str("openudid"),
        clientudid = o.str("clientudid"),
        deviceId = o.str("device_id"),
        installId = o.str("install_id"),
    )

    private fun registerDevice(): Device {
        val now = System.currentTimeMillis() + Random.nextInt(1000)
        val cdid = UUID.randomUUID().toString()
        val openudid = randomHex(8)
        val clientudid = UUID.randomUUID().toString()
        val qs = "ac=wifi&channel=43536163a&aid=1967&app_name=novelapp&version_code=73733" +
            "&version_name=7.3.7.33&device_platform=android&ssmix=a&device_type=P30" +
            "&device_brand=HUAWEI&language=zh&os_api=31&os_version=12" +
            "&openudid=$openudid&manifest_version_code=73733&resolution=1280*720&dpi=240" +
            "&update_version_code=73733&_rticket=$now&cdid=$cdid"
        val header = JsonObject().apply {
            addProperty("display_name", "番茄小说")
            addProperty("update_version_code", 73733)
            addProperty("manifest_version_code", 73733)
            addProperty("aid", 1967)
            addProperty("channel", "43536163a")
            addProperty("package", "com.dragon.read")
            addProperty("app_version", "7.3.7.33")
            addProperty("version_code", 73733)
            addProperty("sdk_version", "3.7.2.cn")
            addProperty("os", "Android")
            addProperty("os_version", "12")
            addProperty("os_api", 31)
            addProperty("device_model", "P30")
            addProperty("device_brand", "HUAWEI")
            addProperty("device_manufacturer", "HUAWEI")
            addProperty("cpu_abi", "arm64-v8a")
            addProperty("density_dpi", 240)
            addProperty("resolution", "1280x720")
            addProperty("language", "zh")
            addProperty("timezone", 8)
            addProperty("access", "wifi")
            addProperty("not_request_sender", 0)
            addProperty("rom_version", "S643.217451.03386707")
            addProperty("cdid", cdid)
            addProperty("openudid", openudid)
            addProperty("clientudid", clientudid)
            addProperty("region", "CN")
            addProperty("tz_name", "Asia/Shanghai")
            addProperty("tz_offset", 28800)
            addProperty("sim_region", "cn")
            addProperty("req_id", UUID.randomUUID().toString())
            addProperty("apk_first_install_time", now - 86400000L)
            addProperty("is_system_app", 0)
            addProperty("sdk_flavor", "china")
        }
        val body = JsonObject().apply {
            addProperty("magic_tag", "ss_app_log")
            add("header", header)
            addProperty("_gen_time", now)
        }
        val req = Request.Builder()
            .url("https://log.snssdk.com/service/2/device_register/?$qs")
            .header("Content-Type", "application/json; charset=utf-8")
            .header(
                "User-Agent",
                "com.dragon.read/73733 (Linux; U; Android 12; zh_CN; P30; Build/S643.217451.03386707;tt-ok/3.12.13.4-tiktok)",
            )
            .header("Accept-Encoding", "identity")
            .post(gson.toJson(body).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("番茄设备注册 HTTP ${resp.code}")
            val d = JsonParser.parseString(text).asJsonObject
            val deviceId = d.optStr("device_id_str").ifBlank { d.str("device_id") }
            val installId = d.optStr("install_id_str").ifBlank { d.str("install_id") }
            if (deviceId.isBlank() || installId.isBlank()) error("番茄设备注册未返回 device_id")
            val dev = Device(
                channel = "43536163a", versionCode = "73733", versionName = "7.3.7.33",
                deviceType = "P30", deviceBrand = "HUAWEI", language = "zh",
                osApi = "31", osVersion = "12", resolution = "1280*720", dpi = "240",
                hostAbi = "arm64-v8a", romVersion = "S643.217451.03386707",
                cdid = cdid, openudid = openudid, clientudid = clientudid,
                deviceId = deviceId, installId = installId,
            )
            val save = JsonObject().apply {
                addProperty("channel", dev.channel)
                addProperty("version_code", dev.versionCode)
                addProperty("version_name", dev.versionName)
                addProperty("device_type", dev.deviceType)
                addProperty("device_brand", dev.deviceBrand)
                addProperty("language", dev.language)
                addProperty("os_api", dev.osApi)
                addProperty("os_version", dev.osVersion)
                addProperty("resolution", dev.resolution)
                addProperty("dpi", dev.dpi)
                addProperty("host_abi", dev.hostAbi)
                addProperty("rom_version", dev.romVersion)
                addProperty("cdid", dev.cdid)
                addProperty("openudid", dev.openudid)
                addProperty("clientudid", dev.clientudid)
                addProperty("device_id", dev.deviceId)
                addProperty("install_id", dev.installId)
            }
            prefs.edit().putString("device", save.toString()).apply()
            return dev
        }
    }

    // ---------------------------------------------------------------- 段评接口

    /**
     * 每段评论数：para_index → 数量。
     * 番茄的 para_index 从 0 起、与正文段落（不含章节标题）0-based 一一对应（0 = 第一段）；
     * 10000 一类特殊位不是段落，跳过。
     */
    @Synchronized
    fun commentStats(itemId: String): Map<Int, Int> {
        val dev = device()
        val (code, text) = signedCall(
            "GET", "/novel/commentapi/idea/list/$itemId/v1/", dev,
            body = null, extraQuery = mapOf("compliance_status" to "1"),
        )
        if (code != 200) return emptyMap()
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return emptyMap()
        val data = root.obj("data")?.obj("data") ?: return emptyMap()
        val out = HashMap<Int, Int>()
        for ((k, v) in data.entrySet()) {
            val idx = k.toIntOrNull() ?: continue
            if (idx < 0 || idx >= 10000) continue
            if (!v.isJsonObject) continue
            val count = v.asJsonObject.int("count")
            if (count > 0) out[idx] = count
        }
        return out
    }

    /** 某段的段评列表（第一页 + cursor 翻页由调用方决定）。 */
    @Synchronized
    fun commentList(
        bookId: String,
        itemId: String,
        paraIndex: Int,
        cursor: String = "",
        count: Int = 20,
    ): FanqiePage {
        val dev = device()
        val body = JsonObject().apply {
            addProperty("chapter_id", itemId)
            addProperty("comment_source", 2)
            addProperty("comment_type", 1)
            addProperty("group_type", 15)
            addProperty("count", count)
            addProperty("sort", 1)
            addProperty("cursor", cursor)
            add("business_param", JsonObject().apply {
                addProperty("book_id", bookId)
                addProperty("item_version", "0")
                addProperty("para_index", paraIndex)
            })
        }
        val (code, text) = signedCall(
            "POST", "/novel/commentapi/comment/list/$itemId/v1/", dev,
            body = gson.toJson(body), extraQuery = mapOf("compliance_status" to "1"),
        )
        if (code != 200) return FanqiePage(emptyList(), "", false, 0)
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: return FanqiePage(emptyList(), "", false, 0)
        val data = root.obj("data") ?: return FanqiePage(emptyList(), "", false, 0)
        val info = data.obj("common_list_info")
        val list = data.get("data_list")?.takeIf { it.isJsonArray }?.asJsonArray
        val comments = ArrayList<FanqieComment>()
        list?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val item = el.asJsonObject
            val cm = item.obj("comment") ?: item
            parseComment(cm, isReply = false)?.let { comments.add(it) }
        }
        return FanqiePage(
            comments = comments,
            cursor = info?.str("cursor").orEmpty(),
            hasMore = info?.get("has_more")?.let { runCatching { it.asBoolean }.getOrDefault(false) } ?: false,
            total = info?.int("total") ?: comments.size,
        )
    }

    /**
     * 段评回复（楼中楼）：POST /novel/commentapi/reply/list/{comment_id}/v1/。
     * 回复哪条只由 URL 里的 comment_id 决定；body 唯一必填 comment_source=5（段评回复专用），
     * count 不给会默认 0 → 空数组；cursor 由上一页 comment_list_info.cursor 带入。
     */
    @Synchronized
    fun commentReplies(
        commentId: String,
        cursor: String = "",
        count: Int = 20,
    ): FanqieReplyPage {
        if (commentId.isBlank()) return FanqieReplyPage(false, emptyList(), "", false, 0, "评论 ID 为空")
        val dev = device()
        val body = JsonObject().apply {
            addProperty("comment_id", commentId)
            addProperty("comment_source", 5)
            addProperty("comment_type", 1)
            addProperty("group_type", 15)
            addProperty("count", count)
            addProperty("cursor", cursor)
        }
        val (code, text) = signedCall(
            "POST", "/novel/commentapi/reply/list/$commentId/v1/", dev,
            body = gson.toJson(body), extraQuery = mapOf("compliance_status" to "0"),
        )
        if (code != 200) return FanqieReplyPage(false, emptyList(), "", false, 0, "番茄回复接口 HTTP $code")
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            ?: return FanqieReplyPage(false, emptyList(), "", false, 0, "番茄回复响应解析失败")
        val data = root.obj("data")
            ?: return FanqieReplyPage(false, emptyList(), "", false, 0, "番茄回复接口无数据")
        val rawList = data.get("reply_list")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return FanqieReplyPage(false, emptyList(), "", false, 0, "番茄回复响应缺少 reply_list")
        val info = data.obj("comment_list_info") ?: data.obj("common_list_info")
        val total = info?.int("total") ?: rawList.size()
        val replies = ArrayList<FanqieComment>()
        rawList.forEach { el ->
            if (!el.isJsonObject) return@forEach
            parseComment(el.asJsonObject, isReply = true)?.let { replies.add(it) }
        }
        // 被风控时也回 200 + code=0，只是 reply_list 为空：第一页 0 条而 total>0 明确报错
        if (replies.isEmpty() && rawList.size() == 0 && total > 0) {
            return FanqieReplyPage(false, emptyList(), "", false, total, "回复列表返回为空（可能被风控）")
        }
        return FanqieReplyPage(
            ok = true,
            replies = replies,
            cursor = info?.str("cursor").orEmpty(),
            hasMore = info?.get("has_more")?.let { runCatching { it.asBoolean }.getOrDefault(false) } ?: false,
            total = total,
        )
    }

    /**
     * 番茄段评 / 回复条目 → FanqieComment：
     * - 段评条目公共块是 common，回复条目是大写 Common（小写兜底）；
     * - 正文 [表情码] 解成 emoji；配图从 content.image_data_list 递归收集（web_url / dynamic_url / expand_web_url）；
     * - 回复的 reply_to_user_info.base_info.user_name 作为「回复 @xx」。
     */
    private fun parseComment(cm: JsonObject, isReply: Boolean): FanqieComment? {
        val common = cm.obj("Common") ?: cm.obj("common") ?: return null
        val contentObj = common.obj("content")
        val content = FanqieEmoticon.decode(contentObj?.str("text").orEmpty().trim())
        val images = collectImages(contentObj?.get("image_data_list"))
        if (content.isEmpty() && images.isEmpty()) return null
        val base = common.obj("user_info")?.obj("base_info")
        val stat = cm.obj("stat")
        val toBase = if (isReply) {
            cm.obj("reply_to_user_info")?.let { it.obj("base_info") ?: it }
        } else null
        return FanqieComment(
            id = if (isReply) cm.str("reply_id") else cm.str("comment_id"),
            nickName = base?.str("user_name").orEmpty().ifBlank { "书友" },
            avatar = base?.str("user_avatar").orEmpty(),
            content = content,
            likeCount = stat?.int("digg_count") ?: 0,
            timeSec = common.get("create_timestamp")?.let { runCatching { it.asLong }.getOrNull() }
                ?: common.get("create_time")?.let { runCatching { it.asLong }.getOrNull() }
                ?: 0L,
            replyCount = stat?.int("reply_count") ?: 0,
            images = images,
            replyToName = if (isReply) toBase?.str("user_name").orEmpty() else "",
        )
    }

    /**
     * content.image_data_list 三种外层形态都吃：
     * A `{ image_data: [...] }`（当前实测）；B `[{...}, ...]`；C 单图对象本身。
     * 每项取 web_url，退回 dynamic_url / expand_web_url。
     */
    private fun collectImages(el: com.google.gson.JsonElement?, depth: Int = 0): List<String> {
        val out = ArrayList<String>()
        fun takeEl(e: com.google.gson.JsonElement?, d: Int) {
            if (e == null || d > 4) return
            if (e.isJsonObject) {
                val o = e.asJsonObject
                val inner = o.get("image_data")
                if (inner != null && (inner.isJsonArray || inner.isJsonObject)) {
                    takeEl(inner, d + 1)
                    return
                }
                val url = o.str("web_url").ifBlank { o.str("dynamic_url") }.ifBlank { o.str("expand_web_url") }
                if (url.startsWith("http", ignoreCase = true)) out.add(url)
                return
            }
            if (e.isJsonArray) {
                e.asJsonArray.forEach { takeEl(it, d + 1) }
            }
        }
        takeEl(el, depth)
        return out
    }

    // ---------------------------------------------------------------- 章节正文（App 协议）

    data class ChapterText(val title: String, val text: String)

    /** registerkey 的 AES 固定密钥（公开协议常量，非账号凭据）。 */
    private const val CRYPT_KEY = "ac25c67ddd8f38c1b37a2348828e222e"

    /**
     * 拉取并解密一章正文（返回纯文本，段首全角缩进、段落之间换行）。
     * 流程与段评共用同一设备身份与四神签名：registerkey 换 v1_key → batch_full 拉密文 → AES-CBC 解密。
     * 失败返回 null（调用方回退/提示）。
     */
    @Synchronized
    fun chapterText(bookId: String, itemId: String): ChapterText? {
        val dev = runCatching { device() }.getOrNull() ?: return null
        val cached = prefs.getString("v1_key", null)
        fetchChapterText(dev, bookId, itemId, cached)?.let { return it }
        if (!cached.isNullOrBlank()) {
            // v1_key 可能过期：清掉缓存重取一次
            prefs.edit().remove("v1_key").apply()
            fetchChapterText(dev, bookId, itemId, null)?.let { return it }
        }
        return null
    }

    private fun fetchChapterText(dev: Device, bookId: String, itemId: String, key: String?): ChapterText? {
        val v1Key = key?.takeIf { it.isNotBlank() } ?: fetchV1Key(dev)?.also {
            prefs.edit().putString("v1_key", it).apply()
        } ?: return null
        val (code, text) = signedCall(
            "GET", "/reading/reader/batch_full/v", dev, body = null,
            extraQuery = linkedMapOf(
                "item_ids" to itemId,
                "key_register_ts" to "0",
                "book_id" to bookId,
                "req_type" to "1",
            ),
        )
        if (code != 200) return null
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return null
        if (root.int("code") != 0) return null
        val data = root.obj("data") ?: return null
        val rawEl = data.get(itemId) ?: return null
        val item: JsonObject = when {
            rawEl.isJsonObject -> rawEl.asJsonObject
            rawEl.isJsonArray && rawEl.asJsonArray.size() > 0 && rawEl.asJsonArray[0].isJsonObject ->
                rawEl.asJsonArray[0].asJsonObject
            else -> return null
        }
        val html = runCatching { decodeChapterContent(item, v1Key) }.getOrNull().orEmpty()
        val paragraphs = parseChapterParagraphs(html)
        if (paragraphs.isEmpty()) return null
        return ChapterText(
            title = item.str("title"),
            text = paragraphs.joinToString("\n") { "　　$it" },
        )
    }

    /** registerkey：payload = LE64(deviceId) || LE64(0)，AES-CBC(CRYPT_KEY, iv=16 位 ASCII hex)，base64(iv+密文)。 */
    private fun fetchV1Key(dev: Device): String? {
        val deviceId = dev.deviceId.toLongOrNull() ?: return null
        val ivText = randomHex(8)
        val iv = ivText.toByteArray(StandardCharsets.US_ASCII)
        val payload = ByteArray(16)
        writeLeU64(payload, 0, deviceId)
        writeLeU64(payload, 8, 0L)
        val ct = aesCbcEncrypt(payload, hex(CRYPT_KEY), iv)
        val content = b64(iv + ct)
        val body = JsonObject().apply {
            addProperty("content", content)
            addProperty("keyver", 1)
        }
        val (code, text) = signedCall(
            "POST", "/reading/crypt/registerkey", dev,
            body = gson.toJson(body), extraQuery = null,
        )
        if (code != 200) return null
        val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return null
        if (root.int("code") != 0) return null
        val keyB64 = root.obj("data")?.str("key").orEmpty()
        if (keyB64.isBlank()) return null
        val raw = runCatching { Base64.getDecoder().decode(keyB64) }.getOrNull() ?: return null
        if (raw.size < 17) return null
        val pt = runCatching {
            aesCbcDecrypt(raw.copyOfRange(16, raw.size), hex(CRYPT_KEY), raw.copyOfRange(0, 16))
        }.getOrNull() ?: return null
        return pt.joinToString("") { "%02X".format(it) }
    }

    /** 章节密文：base64(IV(16) || AES-CBC(v1_key, 密文))；非密文直接 UTF-8；再按 gzip/zlib/raw-deflate 解压。 */
    private fun decodeChapterContent(item: JsonObject, v1KeyHex: String): String {
        val contentStr = item.str("content").ifBlank { item.str("origin_content") }
        if (contentStr.isBlank() || contentStr == "Invalid") return ""
        val cryptStatus = item.int("crypt_status")
        val compressStatus = item.int("compress_status")
        val raw = if (cryptStatus == 0 && v1KeyHex.isNotBlank()) {
            val bytes = Base64.getDecoder().decode(contentStr)
            if (bytes.size < 17) return ""
            aesCbcDecrypt(
                bytes.copyOfRange(16, bytes.size),
                hex(v1KeyHex.lowercase()),
                bytes.copyOfRange(0, 16),
            )
        } else {
            contentStr.toByteArray(StandardCharsets.UTF_8)
        }
        return String(maybeDecompress(raw, compressStatus), StandardCharsets.UTF_8)
    }

    private fun maybeDecompress(data: ByteArray, compressStatus: Int): ByteArray {
        if (data.isEmpty()) return data
        if (data.size >= 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()) {
            runCatching {
                GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
            }.getOrNull()?.let { return it }
        }
        if (data[0] == 0x78.toByte()) {
            runCatching { inflate(data, false) }.getOrNull()?.let { return it }
        }
        if (compressStatus > 0) {
            runCatching { inflate(data, true) }.getOrNull()?.let { return it }
        }
        return data
    }

    private fun inflate(data: ByteArray, raw: Boolean): ByteArray? {
        val inf = Inflater(raw)
        try {
            inf.setInput(data)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            inf.end()
        }
    }

    /** 正文 HTML（<p idx="N">…）→ 段落文本列表（跳过空占位段）。 */
    private fun parseChapterParagraphs(html: String): List<String> {
        if (html.isBlank()) return emptyList()
        val doc = runCatching { Jsoup.parse(html) }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>()
        for (p in doc.select("p")) {
            val t = p.text().trim()
            if (t.isNotEmpty()) out.add(t)
        }
        if (out.isNotEmpty()) return out
        return doc.body()?.text()?.split(Regex("\\r?\\n"))
            ?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
    }

    // ---------------------------------------------------------------- 签名请求

    private var lastSignedAt = 0L

    private fun throttleSigned() {
        val wait = lastSignedAt + 1000L + Random.nextInt(0, 350) - System.currentTimeMillis()
        if (wait > 0) Thread.sleep(wait)
        lastSignedAt = System.currentTimeMillis()
    }

    private fun signedCall(
        method: String,
        path: String,
        device: Device,
        body: String?,
        extraQuery: Map<String, String>?,
    ): Pair<Int, String> {
        throttleSigned()
        val tsMs = System.currentTimeMillis()
        val q = LinkedHashMap<String, String>()
        buildCommonQuery(device, tsMs, q)
        extraQuery?.forEach { (k, v) -> q[k] = v }
        val qs = encodeQuery(q)
        val headers = buildUnsignedHeaders(device, tsMs).toMutableMap()
        if (body != null) headers["Content-Type"] = "application/json"
        headers.putAll(signHeaders(qs, device.deviceId, tsMs / 1000L, device.versionName, device.deviceType, device.osVersion))
        headers["X-Ss-Req-Ticket"] = tsMs.toString()
        val builder = Request.Builder().url("https://$HOST$path?$qs")
        headers.forEach { (k, v) -> builder.header(k, v) }
        val reqBody = body?.toRequestBody("application/json".toMediaType())
        if (method == "POST") builder.post(reqBody ?: "".toRequestBody("application/json".toMediaType()))
        else builder.get()
        client.newCall(builder.build()).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }

    private fun buildCommonQuery(device: Device, tsMs: Long, out: LinkedHashMap<String, String>) {
        val raw = linkedMapOf(
            "iid" to device.installId,
            "device_id" to device.deviceId,
            "ac" to "wifi",
            "channel" to device.channel,
            "aid" to AID.toString(),
            "app_name" to "novelapp",
            "version_code" to device.versionCode,
            "version_name" to device.versionName,
            "device_platform" to "android",
            "os" to "android",
            "ssmix" to "a",
            "device_type" to device.deviceType,
            "device_brand" to device.deviceBrand,
            "language" to device.language,
            "os_api" to device.osApi,
            "os_version" to device.osVersion,
            "manifest_version_code" to device.versionCode,
            "resolution" to device.resolution,
            "dpi" to device.dpi,
            "update_version_code" to device.versionCode,
            "_rticket" to tsMs.toString(),
            "host_abi" to device.hostAbi,
            "cdid" to device.cdid,
            "openudid" to device.openudid,
        )
        for (k in QUERY_ORDER) raw[k]?.let { out[k] = it }
    }

    private fun encodeQuery(params: Map<String, String>): String {
        val sb = StringBuilder()
        for ((k, v) in params) {
            if (sb.isNotEmpty()) sb.append('&')
            sb.append(urlEncode(k)).append('=').append(urlEncode(v))
        }
        return sb.toString()
    }

    /** 对齐 Python quote(safe="")：只保留 A-Za-z0-9-_.~，其余按 UTF-8 %XX。 */
    private fun urlEncode(s: String): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(StandardCharsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                sb.append(ch)
            } else {
                sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 0xF])
            }
        }
        return sb.toString().replace("%2A", "*").replace("%2B", "+")
    }

    private fun buildUnsignedHeaders(device: Device, tsMs: Long): Map<String, String> {
        val vc = device.versionCode
        val rom = device.romVersion.split("+")[0]
        val ua = "com.dragon.read.oversea.gp/$vc (Linux; U; Android ${device.osVersion}; " +
            "zh_CN; ${device.deviceType}; Build/$rom;tt-ok/3.12.13.4-tiktok)"
        val rnd = randomHex(4)
        return linkedMapOf(
            "User-Agent" to ua,
            "Accept" to "application/json; charset=utf-8,application/x-protobuf",
            "Accept-Encoding" to "identity",
            "sdk-version" to "2",
            "passport-sdk-version" to "50564",
            "lc" to "101",
            "x-tt-store-region" to "cn-zj",
            "x-tt-store-region-src" to "did",
            "x-vc-bdturing-sdk-version" to "3.7.2.cn",
            "x-xs-from-web" to "0",
            "X-Ss-Req-Ticket" to tsMs.toString(),
            "x-reading-request" to "$tsMs-$rnd",
            "Cookie" to "store-region=cn-zj; store-region-src=did; install_id=${device.installId}",
        )
    }

    private fun signHeaders(
        queryString: String,
        deviceId: String,
        khronos: Long,
        versionName: String,
        deviceType: String,
        osVersion: String,
    ): Map<String, String> {
        return mapOf(
            "X-Khronos" to khronos.toString(),
            "X-Ladon" to encryptLadon(khronos),
            "X-Helios" to encryptLadon(khronos),
            "X-Argus" to encryptArgus(queryString, khronos, deviceId, versionName, deviceType, osVersion),
        )
    }

    // ---------------------------------------------------------------- 密码学（已核对固定向量）

    private fun randomHex(bytes: Int): String {
        val sb = StringBuilder(bytes * 2)
        repeat(bytes) { sb.append("%02x".format(Random.nextInt(256))) }
        return sb.toString()
    }

    private fun hex(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        return out
    }

    private fun md5Bin(data: ByteArray): ByteArray =
        MessageDigest.getInstance("MD5").digest(data)

    private fun md5Hex(data: ByteArray): String =
        md5Bin(data).joinToString("") { "%02x".format(it) }

    private fun leToU64(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (b[off + i].toLong() and 0xFFL)
        return v
    }

    private fun writeLeU64(b: ByteArray, off: Int, v: Long) {
        for (i in 0 until 8) b[off + i] = (v ushr (8 * i)).toByte()
    }

    private fun ror64(v: Long, n: Int): Long = java.lang.Long.rotateRight(v, n)
    private fun rol64(v: Long, n: Int): Long = java.lang.Long.rotateLeft(v, n)

    private fun pkcs7Pad(data: ByteArray, block: Int): ByteArray {
        val pad = block - (data.size % block)
        val out = ByteArray(data.size + pad)
        System.arraycopy(data, 0, out, 0, data.size)
        for (i in data.size until out.size) out[i] = pad.toByte()
        return out
    }

    private fun aesCbcEncrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun aesCbcDecrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun b64(data: ByteArray): String = Base64.getEncoder().encodeToString(data)

    // ---- Ladon ----

    private fun encryptLadonBlock(table: ByteArray, block: ByteArray): ByteArray {
        var data0 = leToU64(block, 0)
        var data1 = leToU64(block, 8)
        for (i in 0 until 0x22) {
            val h = leToU64(table, i * 8)
            data1 = h xor (data0 + ror64(data1, 8))
            data0 = data1 xor ror64(data0, 0x3D)
        }
        val out = ByteArray(16)
        writeLeU64(out, 0, data0)
        writeLeU64(out, 8, data1)
        return out
    }

    private fun buildLadonHashTable(md5hex: String): ByteArray {
        val b = ByteArray(288)
        val ascii = md5hex.substring(0, 32).toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(ascii, 0, b, 0, ascii.size)
        val q = ArrayList<Long>()
        q.add(leToU64(b, 16))
        q.add(leToU64(b, 24))
        var head = 0
        var bufferB0 = leToU64(b, 0)
        var bufferB8 = leToU64(b, 8)
        for (i in 0 until 0x22) {
            val x9 = bufferB0
            var x8 = ror64(bufferB8, 8)
            x8 += x9
            x8 = x8 xor i.toLong()
            q.add(x8)
            x8 = x8 xor ror64(x9, 61)
            writeLeU64(b, (i + 1) * 8, x8)
            bufferB0 = x8
            bufferB8 = q[head++]
        }
        return b
    }

    private fun encryptLadon(khronos: Long): String {
        val data = "$khronos-$LICENSE_ID-$LADON_AID".toByteArray(StandardCharsets.US_ASCII)
        val random4 = Random.nextBytes(4)
        val keygen = random4 + AID.toString().toByteArray(StandardCharsets.US_ASCII)
        val md5hex = md5Hex(keygen)
        val table = buildLadonHashTable(md5hex)
        val padded = pkcs7Pad(data, 16)
        val out = ByteArrayOutputStream()
        out.write(random4, 0, 4)
        var i = 0
        while (i < padded.size) {
            out.write(encryptLadonBlock(table, padded.copyOfRange(i, i + 16)), 0, 16)
            i += 16
        }
        return b64(out.toByteArray())
    }

    // ---- SM3 ----

    private fun rotl32(x: Int, n: Int): Int {
        val m = n and 31
        return if (m == 0) x else (x shl m) or (x ushr (32 - m))
    }

    private fun loadBE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    private fun storeBE(b: ByteArray, off: Int, v: Int) {
        b[off] = (v ushr 24).toByte()
        b[off + 1] = (v ushr 16).toByte()
        b[off + 2] = (v ushr 8).toByte()
        b[off + 3] = v.toByte()
    }

    private fun sm3(data: ByteArray): ByteArray {
        val v = intArrayOf(
            0x7380166f, 0x4914b2b9, 0x172442d7, 0xda8a0600.toInt(),
            0xa96f30bc.toInt(), 0x163138aa, 0xe38dee4d.toInt(), 0xb0fb0e4e.toInt(),
        )
        val bitLen = data.size.toLong() * 8
        val padLen = ((56 - (data.size + 1) % 64) + 64) % 64
        val msg = ByteArray(data.size + 1 + padLen + 8)
        System.arraycopy(data, 0, msg, 0, data.size)
        msg[data.size] = 0x80.toByte()
        for (i in 0 until 8) msg[msg.size - 1 - i] = (bitLen ushr (8 * i)).toByte()
        val w = IntArray(68)
        val w1 = IntArray(64)
        var off = 0
        while (off < msg.size) {
            for (j in 0 until 16) w[j] = loadBE(msg, off + j * 4)
            for (j in 16 until 68) {
                val x = w[j - 16] xor w[j - 9] xor rotl32(w[j - 3], 15)
                val p1 = x xor rotl32(x, 15) xor rotl32(x, 23)
                w[j] = p1 xor rotl32(w[j - 13], 7) xor w[j - 6]
            }
            for (j in 0 until 64) w1[j] = w[j] xor w[j + 4]
            var a = v[0]; var b = v[1]; var c = v[2]; var d = v[3]
            var e = v[4]; var f = v[5]; var g = v[6]; var h = v[7]
            for (j in 0 until 64) {
                val t = if (j < 16) 0x79cc4519 else 0x7a879d8a
                val ss1 = rotl32(rotl32(a, 12) + e + rotl32(t, j % 32), 7)
                val ss2 = ss1 xor rotl32(a, 12)
                val ff = if (j < 16) (a xor b xor c) else ((a and b) or (a and c) or (b and c))
                val gg = if (j < 16) (e xor f xor g) else ((e and f) or (e.inv() and g))
                val tt1 = ff + d + ss2 + w1[j]
                val tt2 = gg + h + ss1 + w[j]
                d = c; c = rotl32(b, 9); b = a; a = tt1
                h = g; g = rotl32(f, 19); f = e
                e = tt2 xor rotl32(tt2, 9) xor rotl32(tt2, 17)
            }
            v[0] = v[0] xor a; v[1] = v[1] xor b; v[2] = v[2] xor c; v[3] = v[3] xor d
            v[4] = v[4] xor e; v[5] = v[5] xor f; v[6] = v[6] xor g; v[7] = v[7] xor h
            off += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) storeBE(out, i * 4, v[i])
        return out
    }

    private fun deriveInnerKey(): ByteArray {
        val buf = ByteArray(SIGN_KEY.size * 2 + INNER_SALT.size)
        System.arraycopy(SIGN_KEY, 0, buf, 0, SIGN_KEY.size)
        System.arraycopy(INNER_SALT, 0, buf, SIGN_KEY.size, INNER_SALT.size)
        System.arraycopy(SIGN_KEY, 0, buf, SIGN_KEY.size + INNER_SALT.size, SIGN_KEY.size)
        return sm3(buf)
    }

    private fun getBodyHash(stubHex: String?): ByteArray {
        val raw = runCatching {
            if (!stubHex.isNullOrEmpty()) hex(stubHex) else ByteArray(16)
        }.getOrDefault(ByteArray(16))
        return sm3(raw).copyOf(6)
    }

    private fun getQueryHash(query: String): ByteArray {
        val q = if (query.isEmpty()) ByteArray(16) else query.toByteArray(StandardCharsets.UTF_8)
        return sm3(q).copyOf(6)
    }

    // ---- Simon ----

    private fun simonKeyExpansion(key32: ByteArray): LongArray {
        val key = LongArray(73)
        for (i in 1..4) key[i] = leToU64(key32, (i - 1) * 8)
        for (i in 5..72) {
            var tmp = ror64(key[i - 1], 3) xor key[i - 3]
            tmp = tmp xor ror64(tmp, 1)
            val shift = (i - 5) % 62
            val bitI = (SIMON_Z ushr shift) and 1L
            val notPrev = key[i - 4].inv()
            key[i] = notPrev xor tmp xor bitI xor 3L
        }
        return key
    }

    private fun simonEncryptBlock(block: ByteArray, rk: LongArray): ByteArray {
        var x = leToU64(block, 0)
        var y = leToU64(block, 8)
        for (i in 1..72) {
            val tmp = y
            val f = rol64(y, 1) and rol64(y, 8)
            y = x xor f xor rol64(y, 2) xor rk[i]
            x = tmp
        }
        val out = ByteArray(16)
        writeLeU64(out, 0, x)
        writeLeU64(out, 8, y)
        return out
    }

    private fun simonEncrypt(data: ByteArray, key32: ByteArray): ByteArray {
        val rks = simonKeyExpansion(key32)
        val out = ByteArray(data.size)
        var i = 0
        while (i < data.size) {
            val blk = simonEncryptBlock(data.copyOfRange(i, i + 16), rks)
            System.arraycopy(blk, 0, out, i, 16)
            i += 16
        }
        return out
    }

    // ---- protobuf / Argus ----

    private fun varint(v: Long): ByteArray {
        var x = v and 0xFFFFFFFFL
        val out = ByteArrayOutputStream()
        while ((x and 0x7FL.inv()) != 0L) {
            out.write(((x and 0x7F) or 0x80).toInt())
            x = x ushr 7
        }
        out.write(x.toInt())
        return out.toByteArray()
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) out.write(p, 0, p.size)
        return out.toByteArray()
    }

    private fun pbVarint(idx: Int, value: Long): ByteArray =
        concat(varint(idx.toLong() shl 3), varint(value))

    private fun pbBytes(idx: Int, data: ByteArray): ByteArray =
        concat(varint((idx.toLong() shl 3) or 2), varint(data.size.toLong()), data)

    private fun pbStr(idx: Int, s: String): ByteArray = pbBytes(idx, s.toByteArray(StandardCharsets.UTF_8))

    private fun u32Shl(v: Long, n: Int): Long = ((v and 0xFFFFFFFFL) shl n) and 0xFFFFFFFFL

    private fun encryptEncPb(data: ByteArray, length: Int): ByteArray {
        val d = data.copyOf()
        val xa = d.copyOfRange(0, 8)
        for (i in 8 until length) d[i] = (d[i].toInt() xor xa[i % 8].toInt()).toByte()
        var i = 0
        var j = d.size - 1
        while (i < j) {
            val t = d[i]; d[i] = d[j]; d[j] = t
            i++; j--
        }
        return d
    }

    private fun encryptArgus(
        query: String,
        timestamp: Long,
        deviceId: String,
        versionName: String,
        deviceType: String,
        osVersion: String,
    ): String {
        val randVal = (Random.nextInt() and 0x7FFFFFFF).toLong()
        val opt23 = concat(
            pbStr(1, deviceType), pbStr(2, osVersion), pbStr(3, "googleplay"),
            pbVarint(4, 0x48000000L),
        )
        val pb = concat(
            pbVarint(1, u32Shl(0x20200929L, 1)),
            pbVarint(2, 2),
            pbVarint(3, randVal),
            pbStr(4, AID.toString()),
            pbStr(5, deviceId),
            pbStr(6, LICENSE_ID.toString()),
            pbStr(7, versionName),
            pbStr(8, SDK_VERSION_STR),
            pbVarint(9, SDK_VERSION.toLong()),
            pbBytes(10, ByteArray(8)),
            pbVarint(11, 0),
            pbVarint(12, u32Shl(timestamp, 1)),
            pbBytes(13, getBodyHash(null)),
            pbBytes(14, getQueryHash(query)),
            pbVarint(20, 738),
            pbBytes(23, opt23),
        )
        val padded = pkcs7Pad(pb, 16)
        val encPb = simonEncrypt(padded, deriveInnerKey())
        val prefix = byteArrayOf(0xF2.toByte(), 0xF7.toByte(), 0xFC.toByte(), 0xFF.toByte(), 0xF2.toByte(), 0xF7.toByte(), 0xFC.toByte(), 0xFF.toByte())
        val inner = encryptEncPb(concat(prefix, encPb), encPb.size + 8)
        val head = byteArrayOf(0xA6.toByte(), 0x6E, 0xAD.toByte(), 0x9F.toByte(), 0x77, 0x01, 0xD0.toByte(), 0x0C, 0x18)
        val buf = concat(head, inner, "ao".toByteArray(StandardCharsets.US_ASCII))
        val aesKey = md5Bin(SIGN_KEY.copyOfRange(0, 16))
        val aesIv = md5Bin(SIGN_KEY.copyOfRange(16, 32))
        val encrypted = aesCbcEncrypt(buf, aesKey, aesIv)
        return b64(concat(byteArrayOf(0xF2.toByte(), 0x81.toByte()), encrypted))
    }

    // ---------------------------------------------------------------- JSON 小工具

    private fun JsonObject.obj(key: String): JsonObject? {
        val el = get(key) ?: return null
        return if (el.isJsonObject) el.asJsonObject else null
    }

    private fun JsonObject.str(key: String): String {
        val el = get(key) ?: return ""
        return if (el.isJsonPrimitive) runCatching { el.asString }.getOrDefault("") else ""
    }

    private fun JsonObject.optStr(key: String): String {
        val el = get(key) ?: return ""
        if (!el.isJsonPrimitive) return ""
        return runCatching { el.asString }.getOrDefault("")
    }

    private fun JsonObject.int(key: String): Int {
        val el = get(key) ?: return 0
        return if (el.isJsonPrimitive) runCatching { el.asInt }.getOrDefault(0) else 0
    }
}
