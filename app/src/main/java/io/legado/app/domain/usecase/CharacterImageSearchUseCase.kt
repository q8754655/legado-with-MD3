package io.legado.app.domain.usecase

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import splitties.init.appCtx
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class CharacterImageHit(
    val imageUrl: String,
    val thumbnailUrl: String,
    val title: String,
    val sourcePageUrl: String,
)

/**
 * 换图 → 搜图：必应图片搜索公开结果页（免 API Key），按关键词取原图 / 缩略图地址。
 * 选中的原图按「页面 Referer + 桌面 UA」下载到缓存目录再交给裁剪，避开图床防盗链。
 */
class CharacterImageSearchUseCase {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val cache = object : LinkedHashMap<String, List<CharacterImageHit>>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<CharacterImageHit>>?,
        ): Boolean = size > 12
    }

    private val gson = Gson()
    private val hitListType = object : TypeToken<List<CharacterImageHit>>() {}.type
    private val prefs by lazy {
        appCtx.applicationContext.getSharedPreferences("character_image_search_cache_v1", Context.MODE_PRIVATE)
    }

    /** 结果落盘缓存：同一关键词 24 小时内不再打必应（离线和限流时也能看到上次结果）。 */
    private fun loadPersisted(query: String): List<CharacterImageHit>? {
        val at = prefs.getLong(KEY_PREFIX + "at_" + query, 0L)
        if (at <= 0L || System.currentTimeMillis() - at > CACHE_TTL_MS) return null
        val raw = prefs.getString(KEY_PREFIX + "data_" + query, null) ?: return null
        return runCatching { gson.fromJson<List<CharacterImageHit>>(raw, hitListType) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun persist(query: String, hits: List<CharacterImageHit>) {
        val now = System.currentTimeMillis()
        val index = prefs.getString(KEY_PREFIX + "index", null)
            ?.let { runCatching { gson.fromJson<List<String>>(it, object : TypeToken<List<String>>() {}.type) }.getOrNull() }
            .orEmpty()
            .toMutableList()
        index.remove(query)
        index.add(query)
        val editor = prefs.edit()
        while (index.size > MAX_PERSISTED_QUERIES) {
            val old = index.removeAt(0)
            editor.remove(KEY_PREFIX + "data_" + old).remove(KEY_PREFIX + "at_" + old)
        }
        editor.putString(KEY_PREFIX + "data_" + query, gson.toJson(hits, hitListType))
            .putLong(KEY_PREFIX + "at_" + query, now)
            .putString(KEY_PREFIX + "index", gson.toJson(index))
            .apply()
    }

    suspend fun search(query: String, limit: Int = 36): List<CharacterImageHit> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty()) return@withContext emptyList()
            synchronized(cache) { cache[q] }?.let { return@withContext it }
            loadPersisted(q)?.let { persisted ->
                synchronized(cache) { cache[q] = persisted }
                return@withContext persisted
            }
            val encoded = URLEncoder.encode(q, "UTF-8")
            val url =
                "https://cn.bing.com/images/search?q=$encoded&form=HDRSC3&first=1&mkt=zh-CN"
            val html = httpGet(url)
            val hits = parseHits(html).take(limit)
            if (hits.isNotEmpty()) {
                synchronized(cache) { cache[q] = hits }
                persist(q, hits)
            }
            hits
        }

    /** 下载原图到 [destDir]，返回 file:// URI 字符串。 */
    suspend fun download(url: String, referer: String?, destDir: File): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", UA_DESKTOP)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .apply {
                    if (!referer.isNullOrBlank()) header("Referer", referer)
                }
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("图片下载失败（HTTP ${response.code}）")
                val bytes = response.body?.bytes() ?: error("图片下载失败（空响应）")
                if (bytes.isEmpty()) error("图片下载失败（空文件）")
                destDir.mkdirs()
                val file = File(destDir, "char_search_${System.currentTimeMillis()}.img")
                file.writeBytes(bytes)
                Uri.fromFile(file).toString()
            }
        }

    private fun httpGet(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA_DESKTOP)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Referer", "https://cn.bing.com/")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("图片搜索请求失败（HTTP ${response.code}）")
            return response.body?.string().orEmpty()
        }
    }

    private fun parseHits(html: String): List<CharacterImageHit> {
        val result = ArrayList<CharacterImageHit>()
        val seen = HashSet<String>()
        TAG.findAll(html).forEach { match ->
            val tag = match.value
            val mAttr = M_ATTR.find(tag)?.groupValues?.get(1) ?: return@forEach
            if (!mAttr.contains("murl")) return@forEach
            val json = unescapeAttribute(mAttr)
            val obj = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
                ?: return@forEach
            val imageUrl = obj.stringOrEmpty("murl").trim()
            if (!imageUrl.startsWith("http://") && !imageUrl.startsWith("https://")) {
                return@forEach
            }
            if (!seen.add(imageUrl)) return@forEach
            val thumb = obj.stringOrEmpty("turl").trim()
                .takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: imageUrl
            result.add(
                CharacterImageHit(
                    imageUrl = imageUrl,
                    thumbnailUrl = thumb,
                    title = obj.stringOrEmpty("t").trim(),
                    sourcePageUrl = obj.stringOrEmpty("purl").trim(),
                )
            )
        }
        return result
    }

    private fun com.google.gson.JsonObject.stringOrEmpty(key: String): String {
        val el = get(key) ?: return ""
        return if (el.isJsonPrimitive) runCatching { el.asString }.getOrDefault("") else ""
    }

    private fun unescapeAttribute(raw: String): String = raw
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")

    companion object {
        private const val KEY_PREFIX = "cis_"
        private const val MAX_PERSISTED_QUERIES = 40
        private const val CACHE_TTL_MS = 24L * 60 * 60 * 1000
        private const val UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        private val TAG = Regex("""<a[^>]*?class="iusc"[^>]*>""")
        private val M_ATTR = Regex("\\bm=\"([^\"]*)\"")
    }
}
