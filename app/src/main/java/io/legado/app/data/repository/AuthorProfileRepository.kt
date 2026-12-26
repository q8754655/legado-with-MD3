package io.legado.app.data.repository

import android.content.Context
import android.net.Uri
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.help.http.BackstageWebView
import io.legado.app.model.analyzeRule.AnalyzeUrl
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import android.util.Log
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

private val GSON = Gson()
private val profileHttpClient = OkHttpClient.Builder()
    // 不强制 NO_PROXY：用户挂了系统代理/软路由时应当跟着走
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .build()

data class AuthorProfile(
    val author: String = "",
    val avatar: String = "",
    val bio: String = "",
    val authorId: String = "",
    val source: String = "",
    val fetchedAt: Long = 0L
)

object AuthorProfileRepository {

    private const val PREFS_NAME = "author_profile_cache_v2"
    private const val MAX_CACHE_ENTRIES = 400
    private const val CACHE_MS = 7L * 24L * 60L * 60L * 1000L
    private const val FAIL_BACKOFF_MS = 24L * 60L * 60L * 1000L
    private const val WEB_TIMEOUT_MS = 9000L
    private const val SOURCE_TIMEOUT_MS = 9000L
    private const val WEB_FETCH_TIMEOUT_MS = 9000L
    private const val HTTP_FETCH_TIMEOUT_MS = 7000L

    private suspend fun loadRaw(context: Context, author: String, books: List<Book>): AuthorProfile =
        withContext(IO) {
            if (author.isBlank()) return@withContext AuthorProfile()

            val appContext = context.applicationContext
            val preOverride = loadOverride(appContext, author)
            if (preOverride.bio.isNotBlank() && preOverride.avatarPath.isNotBlank() &&
                java.io.File(preOverride.avatarPath).exists()
            ) {
                return@withContext AuthorProfile(
                    author = author,
                    avatar = preOverride.avatarPath,
                    bio = preOverride.bio,
                    source = "manual",
                    fetchedAt = System.currentTimeMillis(),
                )
            }
            val key = cacheKey(author)
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val cached = readCache(prefs, key, author)?.let { old ->
                // 旧版假资料缓存: 导航简介或默认头像视为失效, 强制重抓
                if (isJunkProfile(old)) null else old
            }
            val now = System.currentTimeMillis()

            if (cached != null && now - cached.fetchedAt < CACHE_MS) {
                return@withContext cached
            }

            val lastFail = prefs.getLong("fail_$key", 0L)
            if (now - lastFail < FAIL_BACKOFF_MS) {
                return@withContext cached ?: localProfile(author, books)
            }

            try {
                val fresh = fetchFresh(author, books)
                if (fresh.bio.isBlank() && cached != null) {
                    val cachedBio = if (cached.source == "baike") cleanBaikeBio(cached.bio) else cleanBio(cached.bio)
                    if (cachedBio.isNotBlank()) fresh.copy(bio = cachedBio) else fresh
                } else {
                    fresh
                }.also {
                    // 缓存条数上限：SharedPreferences 无限增长会拖慢启动/备份，超过阈值直接清空重建
                    if (prefs.all.size > MAX_CACHE_ENTRIES) {
                        prefs.edit().clear().apply()
                    }
                    prefs.edit()
                        .putString("profile_$key", GSON.toJson(it.copy(fetchedAt = now)))
                        .putLong("fail_$key", 0L)
                        .apply()
                }
            } catch (e: Exception) {
                prefs.edit().putLong("fail_$key", now).apply()
                cached ?: localProfile(author, books)
            }
        }

    suspend fun load(context: Context, author: String, books: List<Book>): AuthorProfile =
        withContext(IO) {
            val override = loadOverride(context, author)
            val p = loadRaw(context, author, books)
            val mergedBio = override.bio.takeIf { it.isNotBlank() } ?: p.bio
            val manualAvatar = override.avatarPath.takeIf { it.isNotBlank() && java.io.File(it).exists() }
            if (manualAvatar != null) {
                return@withContext p.copy(bio = mergedBio, avatar = manualAvatar, source = "manual")
            }
            val url = p.avatar
            if (url.isBlank() || !url.startsWith("http")) return@withContext p.copy(bio = mergedBio)
            val local = downloadAvatarFile(context, url, p.author.ifBlank { author })
            if (local == null) {
                Log.d("AuthorProfile", "avatar download failed, keep placeholder")
                p.copy(avatar = "", bio = mergedBio)
            } else {
                Log.d("AuthorProfile", "avatar saved=" + local.absolutePath)
                p.copy(avatar = local.absolutePath, bio = mergedBio)
            }
        }

    // ---------------- 应用内手动补充的作者资料（优先于自动抓取） ----------------

    data class AuthorProfileOverride(
        val bio: String = "",
        val avatarPath: String = "",
        val updatedAt: Long = 0L,
    )

    private const val OVERRIDE_PREFS = "author_profile_overrides_v1"

    private fun overrideKey(author: String): String = cacheKey(author)

    fun loadOverride(context: Context, author: String): AuthorProfileOverride {
        if (author.isBlank()) return AuthorProfileOverride()
        val prefs = context.applicationContext.getSharedPreferences(OVERRIDE_PREFS, Context.MODE_PRIVATE)
        val key = overrideKey(author)
        return AuthorProfileOverride(
            bio = prefs.getString("bio_$key", "").orEmpty(),
            avatarPath = prefs.getString("avatar_$key", "").orEmpty(),
            updatedAt = prefs.getLong("at_$key", 0L),
        )
    }

    fun saveOverride(context: Context, author: String, bio: String, avatarPath: String) {
        if (author.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(OVERRIDE_PREFS, Context.MODE_PRIVATE)
        val key = overrideKey(author)
        prefs.edit()
            .putString("bio_$key", bio.trim())
            .putString("avatar_$key", avatarPath)
            .putLong("at_$key", System.currentTimeMillis())
            .apply()
    }

    fun saveAvatarFromUri(context: Context, author: String, uri: Uri): String? = runCatching {
        val dir = java.io.File(context.applicationContext.filesDir, "author_avatars")
        if (!dir.exists()) dir.mkdirs()
        val file = java.io.File(dir, "manual_" + overrideKey(author) + ".img")
        context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        } ?: return@runCatching null
        if (file.length() > 0 && isDecodableImage(file)) file.absolutePath else {
            file.delete()
            null
        }
    }.onFailure { Log.d("AuthorProfile", "manual avatar err=" + it.message) }.getOrNull()

    fun clearOverride(context: Context, author: String) {
        if (author.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(OVERRIDE_PREFS, Context.MODE_PRIVATE)
        val key = overrideKey(author)
        val old = prefs.getString("avatar_$key", null)
        prefs.edit().remove("bio_$key").remove("avatar_$key").remove("at_$key").apply()
        if (!old.isNullOrBlank()) runCatching { java.io.File(old).takeIf { it.name.startsWith("manual_") }?.delete() }
    }

    private fun downloadAvatarFile(context: Context, url: String, author: String): java.io.File? {
        return runCatching {
            val dir = java.io.File(context.applicationContext.filesDir, "author_avatars")
            if (!dir.exists()) dir.mkdirs()
            // 文件名带上头像 URL 的 hash：头像换了 URL 会下载新文件，不会一直复用旧头像
            val file = java.io.File(dir, cacheKey(author.trim().lowercase(Locale.ROOT) + "|" + url) + ".img")
            if (file.exists() && file.length() > 0 && isDecodableImage(file)) return@runCatching file
            if (file.exists()) file.delete()
            val req = Request.Builder().url(url)
                .header("User-Agent", "Mozilla/5.0")
                .build()
            profileHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val bytes = resp.body?.bytes() ?: return@runCatching null
                if (bytes.isEmpty()) return@runCatching null
                // 校验确实是图片（否则一次 200 的错误页会被永久当成头像）
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
                val tmp = java.io.File(dir, file.name + ".tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) {
                    file.writeBytes(bytes)
                    tmp.delete()
                }
                file
            }
        }.onFailure { Log.d("AuthorProfile", "avatar dl err=" + it.message) }.getOrNull()
    }

    private fun isDecodableImage(file: java.io.File): Boolean = runCatching {
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
        opts.outWidth > 0 && opts.outHeight > 0
    }.getOrDefault(false)

    private suspend fun fetchFresh(author: String, books: List<Book>): AuthorProfile = coroutineScope {
        // 各数据源彼此独立，并发抓取并各自限时：串行时最坏要等 3 个 WebView 各 20s，
        // 打开作者页要空等一分钟以上；并发后总耗时 ≈ 最慢的一路（≤ 9s）。
        val sourceDeferred = async {
            withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                runCatching { fetchFromBookSource(author, books) }.getOrNull()
            }
        }
        val qidianDeferred = async {
            withTimeoutOrNull(WEB_FETCH_TIMEOUT_MS) {
                runCatching { fetchQidian(author) }.getOrNull()
            }
        }
        val baikeDeferred = async {
            withTimeoutOrNull(WEB_FETCH_TIMEOUT_MS) {
                runCatching { fetchBaike(author) }.getOrNull()
            }
        }
        val kuaiDongDeferred = async {
            withTimeoutOrNull(HTTP_FETCH_TIMEOUT_MS) {
                runCatching { fetchKuaiDong(author, books) }.getOrDefault("")
            }
        }

        var avatar = ""
        var bio = ""
        var authorId = ""
        var source = ""
        var qidianBio = ""

        // 1. 在线书源详情页: 只取头像, 书的简介不作作者简介
        sourceDeferred.await()?.let { sp ->
            avatar = cleanAvatar(sp.avatar)
            source = sp.source
        }

        // 2. 起点: 只取作者 ID 与头像, 短 bio 暂存最后兜底 (起点简介极少, 且页面导航易被误抓)
        qidianDeferred.await()?.let { q ->
            authorId = q.authorId
            if (avatar.isBlank()) avatar = cleanAvatar(q.avatar)
            qidianBio = cleanBio(q.bio)
        }

        // 3. 百度百科: 作者简介权威主来源 (用户定案: 百科最准)
        //    用 cleanBaikeBio 专用清洗, 不套起点导航黑名单(百科简介常含"起点中文网"等真实描述词)
        baikeDeferred.await()?.let { b ->
            val bv = cleanBaikeBio(b.bio)
            if (bv.isNotBlank()) {
                bio = bv
                source = "baike"
            }
            if (avatar.isBlank()) avatar = cleanAvatar(b.avatar)
        }

        // 3.5 快懂百科完整概述补全 (百度百科 abstract 只有 200 字截断；词条内容需通过作家校验)
        val kdBio = kuaiDongDeferred.await().orEmpty()
        if (kdBio.length > bio.length) {
            bio = kdBio
            source = "baike"
        }

        // 4. Bing 搜索兜底（纯 OkHttp，比 WebView 快得多）
        if (bio.isBlank()) {
            val bing = withTimeoutOrNull(HTTP_FETCH_TIMEOUT_MS) {
                runCatching { fetchBing(author) }.getOrNull()
            }
            if (!bing.isNullOrBlank()) {
                val cleaned = cleanBio(bing)
                if (cleaned.length > bio.length) {
                    bio = cleaned
                    source = "search"
                }
            }
        }

        // 5. 本地 EPUB 书籍简介兜底
        if (bio.isBlank()) {
            val local = cleanBio(localIntro(books))
            if (local.length > bio.length) {
                bio = local
                source = "local"
            }
        }

        // 6. 起点短 bio 最后兜底 (已过滤导航噪声)
        if (bio.isBlank() && qidianBio.isNotBlank()) {
            bio = qidianBio
            source = "qidian"
        }

        AuthorProfile(
            author = author,
            avatar = avatar,
            bio = bio,
            authorId = authorId,
            source = source,
            fetchedAt = System.currentTimeMillis()
        )
    }

    private suspend fun fetchFromBookSource(author: String, books: List<Book>): AuthorProfile {
        for (book in books) {
            val origin = book.origin
            if (origin.isBlank() || !book.bookUrl.contains("://")) continue
            val bookSource = runCatching { appDb.bookSourceDao.getBookSource(origin) }.getOrNull()
                ?: continue

            val html = runCatching {
                AnalyzeUrl(
                    mUrl = book.bookUrl,
                    baseUrl = bookSource.bookSourceUrl,
                    source = bookSource,
                    ruleData = book,
                    coroutineContext = currentCoroutineContext()
                ).getStrResponseAwait(useWebView = false).body
            }.getOrNull() ?: continue

            val parsed = runCatching {
                val doc = Jsoup.parse(html)
                val exact = author.trim()
                var avatar = ""
                val nodes = doc.select("a[href], span, div, h1, h2, h3, h4")
                for (node in nodes) {
                    val text = node.text().trim()
                    val title = node.attr("title").trim()
                    if (text != exact && title != exact) continue
                    var scope = node
                    repeat(3) {
                        if (avatar.isBlank()) {
                            val images = scope.select("img[src], img[data-src]")
                            for (img in images) {
                                val raw = img.attr("data-src").ifBlank { img.attr("src") }
                                val lower = (raw + " " + img.attr("alt") + " " + img.className()).lowercase(Locale.ROOT)
                                if ((lower.contains("avatar") || lower.contains("author") ||
                                            lower.contains("head") || lower.contains("photo") ||
                                            lower.contains("portrait") || lower.contains("user")) &&
                                    !lower.contains("cover") && !lower.contains("default")
                                ) {
                                    avatar = absoluteUrl(book.bookUrl, raw)
                                    break
                                }
                            }
                        }
                        scope = scope.parent() ?: return@repeat
                    }
                    if (avatar.isNotBlank()) break
                }
                AuthorProfile(
                    avatar = avatar,
                    bio = "",
                    source = if (avatar.isNotBlank()) "source" else ""
                )
            }.getOrDefault(AuthorProfile())
            if (parsed.avatar.isNotBlank()) return parsed
        }
        return AuthorProfile()
    }

    private fun absoluteUrl(base: String, raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching {
            if (raw.contains("://")) raw else URL(URL(base), raw).toString()
        }.getOrDefault(raw)
    }

    private suspend fun fetchQidian(author: String): AuthorProfile? {
        val encoded = URLEncoder.encode(author, "UTF-8")
        val searchJs = """
            (function() {
              var name = ${GSON.toJson(author)};
              var links = Array.prototype.slice.call(document.querySelectorAll('a[href*="author/"]'));
              var hit = null;
              for (var i = 0; i < links.length; i++) {
                var a = links[i];
                var text = ((a.innerText || a.textContent || '') + '').trim();
                var title = a.getAttribute('title') || '';
                if ((text === name || title === name) && /author\/(\d+)/.test(a.href)) {
                  hit = a;
                  break;
                }
              }
              if (!hit) return JSON.stringify({authorId:'', avatar:'', bio:''});
              var m = hit.href.match(/author\/(\d+)/);
              var card = hit.closest('li, div');
              var avatar = '';
              if (card) {
                var imgs = Array.prototype.slice.call(card.querySelectorAll('img'));
                for (var j = 0; j < imgs.length; j++) {
                  var src = imgs[j].src || imgs[j].getAttribute('data-src') || '';
                  if (src && /author|avatar|user|head/i.test(src) && !/images\/user|default|noavatar|placeholder|logo/i.test(src)) { avatar = src; break; }
                }
              }
              return JSON.stringify({authorId: m ? m[1] : '', avatar: avatar, bio: ''});
            })()
        """.trimIndent()
        val searchJson = fetchJson("https://www.qidian.com/search?kw=$encoded", searchJs)
        val authorId = searchJson?.stringMember("authorId").orEmpty()
        var avatar = searchJson?.stringMember("avatar").orEmpty()
        var bio = ""

        if (authorId.isNotBlank()) {
            val authorJs = """
                (function() {
                  var avatar = '';
                  var imgs = Array.prototype.slice.call(document.querySelectorAll('img'));
                  for (var i = 0; i < imgs.length; i++) {
                var src = imgs[i].src || imgs[i].getAttribute('data-src') || '';
                if (src && /avatar|head|photo|portrait|user/i.test(src) && !/images\/user|default|noavatar|placeholder|logo/i.test(src)) { avatar = src; break; }
                  }
                  var bio = '';
                  var navBlack = /起点中文网|全部分类|作家专区|我的书架|注册|登录|搜索|排行榜|免费阅读|下载APP/;
                  var nodes = Array.prototype.slice.call(document.querySelectorAll('p, span, div'));
                  for (var j = 0; j < nodes.length; j++) {
                    var el = nodes[j];
                    var text = ((el.innerText || el.textContent || '') + '').trim();
                    if (navBlack.test(text)) continue;
                    if (text.length >= 10 && text.length <= 180 && /作家|白金|大神|代表|题材|作品/.test(text) && el.children.length < 3) {
                      bio = text;
                      break;
                    }
                  }
                  return JSON.stringify({avatar: avatar, bio: bio});
                })()
            """.trimIndent()
            fetchJson("https://my.qidian.com/author/$authorId/", authorJs)?.let { detail ->
                if (avatar.isBlank()) avatar = detail.stringMember("avatar").orEmpty()
                bio = detail.stringMember("bio").orEmpty()
            }
        }

        if (authorId.isBlank() && avatar.isBlank() && bio.isBlank()) return null
        return AuthorProfile(avatar = avatar, bio = bio, authorId = authorId, source = "qidian")
    }

    private suspend fun fetchBaike(author: String): AuthorProfile? {
        val encoded = URLEncoder.encode(author, "UTF-8")

        // 主路径: 百度百科开放 API (BaikeLemmaCardApi), 纯 JSON + OkHttp,
        // 绕开 baike.baidu.com/item 页面对 WebView/客户端返回的安全验证 captcha。
        // abstract = 权威概述, image = 词条头像。
        val apiUrl = "https://baike.baidu.com/api/openapi/BaikeLemmaCardApi" +
            "?scope=103&format=json&appid=379020&bk_key=$encoded"
        val apiBody = runCatching {
            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .header("Referer", "https://baike.baidu.com/")
                .build()
            profileHttpClient.newCall(req).execute().use { resp ->
                Log.d("AuthorProfile", "baike status=" + resp.code)
                resp.body?.string().orEmpty()
            }
        }.onFailure { Log.d("AuthorProfile", "baike err=" + it.message) }
            .getOrNull().also { Log.d("AuthorProfile", "baike len=" + (it?.length ?: -1)) }
        if (!apiBody.isNullOrBlank()) {
            val json = runCatching {
                GSON.fromJson(apiBody.trim(), JsonObject::class.java)
            }.getOrNull()
            if (json != null) {
                var abstract = json.stringMember("abstract").orEmpty()
                var image = json.stringMember("image").orEmpty()
                // key 不匹配则放弃 (避免同名不同人/消歧义)
                val key = json.stringMember("key").orEmpty()
                if (key.isNotBlank() && key != author.trim()) {
                    val cardHit = runCatching {
                        json.getAsJsonArray("card")?.any { el ->
                            el.isJsonObject && el.asJsonObject.getAsJsonArray("value")
                                ?.any { v -> v.asString.contains(author.trim()) } == true
                        } == true
                    }.getOrDefault(false)
                    if (!cardHit) abstract = ""
                }
                if (abstract.isNotBlank() || image.isNotBlank()) {
                    return AuthorProfile(
                        bio = abstract,
                        avatar = image,
                        source = "baike"
                    )
                }
            }
        }

        // 兜底路径: 词条页面 WebView 解析 (多数情况会被安全验证拦, 保留兼容)
        val js = """
            (function() {
              function clean(s) {
                return ((s || '') + '')
                  .replace(/\[\d+\]/g, '')            // 去 [1] [2] 引用角标
                  .replace(/百度百科$/, '')           // 去 meta 描述尾巴
                  .replace(/\s+/g, ' ').trim();
              }
              var summary = '';
              // 多套选择器兜底, 覆盖百科改版后的多种容器
              var sels = [
                '.lemma-summary .content', '.lemma-summary',
                '[class*="lemma-summary"]', '.lemma-desc',
                '.basic-info + div', 'div.para'
              ];
              for (var i = 0; i < sels.length && !summary; i++) {
                var el = document.querySelector(sels[i]);
                if (el) summary = clean(el.innerText || el.textContent || '');
              }
              // meta 描述/og 兜底 (百科 description 通常就是概述)
              var metas = ['meta[name="description"]', 'meta[property="og:description"]'];
              for (var k = 0; k < metas.length && !summary; k++) {
                var m = document.querySelector(metas[k]);
                if (m) summary = clean(m.content || '');
              }
              // 多段 para 聚合 (若上面只拿到很短的段落)
              if (summary.length < 40) {
                var par = document.querySelectorAll('.lemma-summary .para, div.para');
                var joined = '';
                for (var p = 0; p < par.length && joined.length < 300; p++) {
                  var t = clean(par[p].innerText || par[p].textContent || '');
                  if (t.length > 8) joined += (joined ? ' ' : '') + t;
                }
                if (joined.length > summary.length) summary = joined;
              }
              var avatar = '';
              var og = document.querySelector('meta[property="og:image"]');
              if (og) avatar = og.content || '';
              if (!avatar) {
                var img = document.querySelector('.summary-pic img, .logo img');
                if (img) avatar = img.src || img.getAttribute('data-src') || '';
              }
              return JSON.stringify({bio: summary.slice(0, 600), avatar: avatar});
            })()
        """.trimIndent()
        val json = fetchJson("https://baike.baidu.com/item/$encoded", js) ?: return null
        return AuthorProfile(
            avatar = json.stringMember("avatar").orEmpty(),
            bio = json.stringMember("bio").orEmpty(),
            source = "baike"
        )
    }


    // 快懂百科(baike.com)完整概述: 百度百科 API 的 abstract 固定 200 字截断,
    // 快懂百科词条页 div.baike-render-paragraph 是完整的履历式概述(实测天蚕土豆 3 段 ~960 字)。
    // 只取概述段落, 不掺章节正文/导航/作品列表/参考资料。
    private suspend fun fetchKuaiDong(author: String, books: List<Book> = emptyList()): String {
        if (author.isBlank()) return ""
        val url = "https://www.baike.com/wiki/" + URLEncoder.encode(author, "UTF-8")
        val html = runCatching {
            val req = Request.Builder().url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .build()
            profileHttpClient.newCall(req).execute().use { resp ->
                Log.d("AuthorProfile", "kuaidong status=" + resp.code)
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            }
        }.onFailure { Log.d("AuthorProfile", "kuaidong err=" + it.message) }
            .getOrNull() ?: return ""

        return runCatching {
            val doc = Jsoup.parse(html)
            val sb = StringBuilder()
            val paras = doc.select("div.baike-render-paragraph")
            for (el in paras) {
                val t = el.text()
                    .replace(Regex("[\\[\\]\\d]"), "")
                    .replace(0.toChar().toString(), "")
                    .replace(Regex("[\\u00a0\\s]+"), " ")
                    .trim()
                // 防护: 不把内嵌 JSON / 章节正文 / 参考资料带进简介
                if (t.contains("nodeId") || t.contains("attrs") || t.contains("\\\"type\\\"")
                    || t.startsWith("参考资料") || t.length > 1500) break
                if (t.length >= 8) {
                    if (sb.isNotEmpty()) sb.append(" ")
                    sb.append(t)
                }
            }
            if (sb.isEmpty()) {
                doc.selectFirst("meta[name=description]")?.attr("content")?.let { sb.append(it) }
            }
            val raw = sb.toString()
            Log.d("AuthorProfile", "kuaidong len=" + raw.length)
            // 快懂百科概述是权威正文, 不套 cleanBaikeBio 的导航黑名单(避免"搜索"等描述词误杀)
            val cleaned = cleanText(raw, 1600)
            // 词条按名字直接拼 URL，可能命中同名素人/同名公司：至少要像作家词条，
            // 或提到了该作者书架里某本书的名字，否则宁可不用（避免张冠李戴盖掉百科简介）。
            val looksLikeAuthor = cleaned.contains("作家") || cleaned.contains("作者") ||
                cleaned.contains("小说") || cleaned.contains("网络文学")
            val mentionsBook = books.any { it.name.length >= 2 && cleaned.contains(it.name) }
            if (looksLikeAuthor || mentionsBook) cleaned else ""
        }.onFailure { Log.d("AuthorProfile", "kuaidong parse err=" + it.message) }.getOrDefault("")
    }

    private suspend fun fetchBing(author: String): String? {
        val query = URLEncoder.encode("$author 作家 简介", "UTF-8")
        val html = runCatching { httpGet("https://www.bing.com/search?q=$query") }.getOrNull()
            ?: return null
        val doc = Jsoup.parse(html)
        for (li in doc.select("li.b_algo")) {
            val p = li.selectFirst("p")?.text().orEmpty()
            val text = p.ifBlank { li.text() }
            if (text.contains(author) && text.length >= 12) return text
        }
        return null
    }

    private fun httpGet(url: String): String? = runCatching {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .build()
        profileHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            resp.body?.string()
        }
    }.getOrNull()

    private suspend fun fetchJson(url: String, javaScript: String?): JsonObject? {
        val body = webBody(url, javaScript) ?: return null
        val text = body.trim()
        if (text.isBlank() || text == "null") return null
        return runCatching { GSON.fromJson(text, JsonObject::class.java) }.getOrNull()
    }

    private suspend fun webBody(url: String, javaScript: String?): String? {
        return runCatching {
            val webView = if (javaScript.isNullOrBlank()) {
                BackstageWebView(url = url, timeout = WEB_TIMEOUT_MS)
            } else {
                BackstageWebView(url = url, javaScript = javaScript, timeout = WEB_TIMEOUT_MS)
            }
            webView.getStrResponse().body
        }.getOrNull()
    }

    private fun localProfile(author: String, books: List<Book>): AuthorProfile =
        AuthorProfile(
            author = author,
            bio = localIntro(books),
            source = "local",
            fetchedAt = System.currentTimeMillis()
        )

    private fun localIntro(books: List<Book>): String {
        val texts = books.mapNotNull { book ->
            (book.customIntro ?: book.intro)?.takeIf { it.length >= 12 }
        }.distinct().take(2)
        return cleanText(texts.joinToString("  "), 300)
    }

    private fun readCache(
        prefs: android.content.SharedPreferences,
        key: String,
        author: String
    ): AuthorProfile? {
        val json = prefs.getString("profile_$key", null) ?: return null
        return runCatching {
            val p = GSON.fromJson(json, AuthorProfile::class.java)
            if (p.author == author) p else p.copy(author = author)
        }.getOrNull()
    }

    private fun cacheKey(author: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest(author.trim().lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun cleanText(value: String?, max: Int): String =
        value.orEmpty()
            .replace(Regex("[\\u00a0\\s]+"), " ")
            .trim()
            .take(max)

    private fun cleanUrl(value: String?): String =
        value.orEmpty().trim().replace("&amp;", "&")

    // 强导航词: 页面菜单特有, 命中任一即判假; 题材词在真实简介里常见, 累计多个才算导航
    private val BIO_NAV_STRONG = listOf(
        "起点中文网", "全部分类", "作家专区", "我的书架", "搜索", "注册", "登录",
        "排行榜", "免费阅读", "下载APP", "客户端"
    )
    private val BIO_NAV_WEAK = listOf(
        "玄幻", "都市", "仙侠", "科幻", "诸天无限", "游戏", "历史", "完本", "免费"
    )

    private fun cleanBio(value: String?, max: Int = 300): String {
        val text = cleanText(value, max)
        if (text.length < 12) return ""
        if (BIO_NAV_STRONG.any { text.contains(it) }) return ""
        if (BIO_NAV_WEAK.count { text.contains(it) } >= 3) return ""
        return text
    }

    // 百度百科专用清洗: 百科简介含"起点中文网/阅文集团/都市题材"等真实描述词,
    // 不能套 cleanBio 的导航黑名单, 否则权威简介被误杀成空 -> 兜底到书籍简介。
    private fun cleanBaikeBio(value: String?, max: Int = 1600): String {
        val text = cleanText(value, max)
            .replace(Regex("\\[\\d+\\]"), "")       // 去 [1][2] 引用角标
            .replace(Regex("[\\u00a0\\s]+"), " ")
            .trim()
        if (text.length < 12) return ""
        // 仅拦截真正的页面壳/错误页, 不拦描述性词汇
        if (text.startsWith("百度百科") && text.length < 40) return ""
        if (BIO_NAV_STRONG.count { text.contains(it) } >= 3) return ""
        return text
    }

    // 起点/百科默认头像占位图: images/user.bcb60..png 等, 不作为真实头像
    private val AVATAR_NOISE = listOf(
        "images/user", "default", "noavatar", "placeholder", "logo", "/user.png", "user.bcb"
    )

    private fun cleanAvatar(value: String?): String {
        val url = cleanUrl(value)
        if (url.isBlank()) return ""
        val lower = url.lowercase(Locale.ROOT)
        if (AVATAR_NOISE.any { lower.contains(it) }) return ""
        return url
    }

    private fun isJunkProfile(p: AuthorProfile): Boolean {
        if (p.avatar.isBlank() && p.bio.isBlank()) return true
        if (p.avatar.isNotBlank() && cleanAvatar(p.avatar).isBlank()) return true
        if (p.bio.isNotBlank()) {
            val cleaned = if (p.source == "baike") cleanBaikeBio(p.bio) else cleanBio(p.bio)
            if (cleaned.isBlank()) return true
        }
        return false
    }

    private fun JsonObject.stringMember(name: String): String? =
        this.get(name)?.takeIf { it.isJsonPrimitive }?.asString
}
