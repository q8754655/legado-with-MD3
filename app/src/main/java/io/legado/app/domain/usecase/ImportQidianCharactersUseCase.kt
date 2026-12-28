package io.legado.app.domain.usecase

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.data.entities.BookCharacterProfile
import io.legado.app.domain.gateway.BookKnowledgeGateway
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

/**
 * 读取起点官方角色卡（起点读书 H5 公开页面，免登录）：
 * - 书籍页 `https://m.qidian.com/book/{bookId}/` 的 `pageData.bookExtra.roleList`：
 *   角色名 / 定位（主角、配角…）/ 头像 / 人气 / 标签；
 * - 角色页 `https://m.qidian.com/role/{bookId}_{roleId}.html` 的
 *   `pageData.bookAlbum.RoleInfo(+List)`：角色档案正文（性格、称号、所属势力等）。
 *
 * 书源或本地书的 bookUrl 里没有起点书号时，用起点搜书页按书名 + 作者匹配。
 */
class ImportQidianCharactersUseCase(
    private val bookKnowledgeGateway: BookKnowledgeGateway,
) {
    data class ImportResult(val total: Int, val added: Int, val updated: Int)

    private data class QidianRole(
        val roleId: String,
        val name: String,
        val position: String,
        val avatar: String,
        val likes: Long,
        val tags: List<String>,
    )

    private data class QidianDossier(
        val personality: String = "",
        val summary: String = "",
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun import(bookUrl: String, bookName: String, author: String): ImportResult =
        withContext(Dispatchers.IO) {
            val bookId = extractQidianBookId(bookUrl)
                ?: searchQidianBookId(bookName, author)
                ?: error("起点没有搜到《$bookName》，可检查书名、作者是否与起点一致")
            val bookHtml = httpGet("https://m.qidian.com/book/$bookId/")
            val bookData = pageData(bookHtml)
                ?: error("起点书籍页解析失败，可能被风控或页面改版")
            val info = bookData.objectOrNull("bookInfo")
            val gender = bookData.string("gender").ifBlank { info?.string("gender").orEmpty() }
            val roles = parseRoles(bookData.objectOrNull("bookExtra"))
            if (roles.isEmpty()) error("起点这本书还没有公开角色卡")
            val dossiers = fetchDossiers(bookId, roles.firstOrNull()?.roleId)
            saveRoles(bookUrl, roles, dossiers, gender)
        }

    /**
     * 自动导入：同一本书只自动尝试一次，失败不抛异常。
     * 网络/HTTP 异常不记「已尝试」，下次打开还会再试；
     * 起点搜不到这本书、书没有公开角色卡等确定结果则记下，避免每次进详情页都请求起点。
     */
    suspend fun autoImportOnce(bookUrl: String, bookName: String, author: String): ImportResult? =
        withContext(Dispatchers.IO) {
            if (bookUrl.isBlank()) return@withContext null
            if (bookKnowledgeGateway.hasQidianAutoImportTried(bookUrl)) return@withContext null
            try {
                val result = import(bookUrl, bookName, author)
                if (result.total > 0) bookKnowledgeGateway.markQidianAutoImportTried(bookUrl)
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                null
            } catch (e: Throwable) {
                bookKnowledgeGateway.markQidianAutoImportTried(bookUrl)
                null
            }
        }

    private suspend fun saveRoles(
        bookUrl: String,
        roles: List<QidianRole>,
        dossiers: Map<String, QidianDossier>,
        gender: String,
    ): ImportResult {
        val existing = bookKnowledgeGateway.getCharacterProfiles(bookUrl, limit = 200)
        val byName = existing.associateBy { it.name.trim() }
        val female = gender.equals("female", ignoreCase = true)
        val now = System.currentTimeMillis()
        var added = 0
        var updated = 0
        roles.forEach { role ->
            val old = byName[role.name]
            val dossier = dossiers[role.roleId]
            val summary = dossier?.summary?.takeIf { it.isNotBlank() }
                ?: if (role.likes > 0) "起点角色卡 · 人气 ${role.likes}" else ""
            val mappedRole = mapRole(role.position, female)
            if (old == null) {
                bookKnowledgeGateway.upsertCharacterProfile(
                    BookCharacterProfile(
                        id = role.roleId.takeIf { it.isNotBlank() }?.let { "qidian_$it" }
                            ?: Uuid.random().toString(),
                        bookUrl = bookUrl,
                        name = role.name,
                        avatarUri = role.avatar.takeIf { it.isNotBlank() },
                        tagsJson = GSON.toJson(role.tags),
                        role = mappedRole,
                        personality = dossier?.personality.orEmpty(),
                        summary = summary,
                        source = BookCharacterProfile.SOURCE_IMPORT,
                        confidence = 1f,
                        createdAt = now,
                        updatedAt = now,
                    )
                )
                added++
            } else {
                val oldTags = GSON.fromJsonArray<String>(old.tagsJson).getOrNull().orEmpty()
                val mergedTags = (oldTags + role.tags)
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .distinct()
                    .take(8)
                bookKnowledgeGateway.upsertCharacterProfile(
                    old.copy(
                        avatarUri = old.avatarUri?.takeIf { it.isNotBlank() }
                            ?: role.avatar.takeIf { it.isNotBlank() },
                        tagsJson = if (mergedTags.isEmpty()) old.tagsJson else GSON.toJson(mergedTags),
                        role = old.role.ifBlank { mappedRole },
                        personality = old.personality.ifBlank { dossier?.personality.orEmpty() },
                        summary = old.summary.ifBlank { summary },
                        updatedAt = now,
                    )
                )
                updated++
            }
        }
        return ImportResult(total = roles.size, added = added, updated = updated)
    }

    private fun mapRole(position: String, female: Boolean): String = when {
        position.contains("女主") || position.contains("女一") ->
            BookCharacterProfile.ROLE_FEMALE_LEAD
        position.contains("男主") || position.contains("男一") ->
            BookCharacterProfile.ROLE_MALE_LEAD
        position.contains("主角") ->
            if (female) BookCharacterProfile.ROLE_FEMALE_LEAD
            else BookCharacterProfile.ROLE_MALE_LEAD
        position.contains("女") ->
            BookCharacterProfile.ROLE_FEMALE_SUPPORTING
        else ->
            BookCharacterProfile.ROLE_MALE_SUPPORTING
    }

    private fun parseRoles(extra: JsonObject?): List<QidianRole> {
        val list = extra?.arrayOrNull("roleList") ?: return emptyList()
        val result = ArrayList<QidianRole>()
        val seen = HashSet<String>()
        list.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val o = el.asJsonObject
            val name = o.string("roleName").trim()
            if (name.isBlank() || !seen.add(name)) return@forEach
            val tags = o.arrayOrNull("tagList")?.mapNotNull { tagEl ->
                if (!tagEl.isJsonObject) return@mapNotNull null
                tagEl.asJsonObject.string("tagName").trim().takeIf { it.isNotBlank() }
            }.orEmpty().distinct().take(8)
            result.add(
                QidianRole(
                    roleId = o.string("roleId").trim(),
                    name = name,
                    position = o.string("position").trim(),
                    avatar = normalizeUrl(o.string("roleHeadIcon")),
                    likes = o.string("likes").toLongOrNull() ?: 0L,
                    tags = tags,
                )
            )
        }
        return result
    }

    private fun fetchDossiers(bookId: String, firstRoleId: String?): Map<String, QidianDossier> {
        if (firstRoleId.isNullOrBlank()) return emptyMap()
        val html = runCatching {
            httpGet("https://m.qidian.com/role/${bookId}_$firstRoleId.html")
        }.getOrNull() ?: return emptyMap()
        val album = pageData(html)?.objectOrNull("bookAlbum") ?: return emptyMap()
        val map = HashMap<String, QidianDossier>()
        fun put(roleId: String, contentHtml: String?) {
            if (roleId.isBlank() || contentHtml.isNullOrBlank() || map.containsKey(roleId)) return
            map[roleId] = parseDossier(contentHtml)
        }
        album.objectOrNull("RoleInfo")?.let { role ->
            put(role.string("RoleId"), role.string("Content"))
        }
        album.arrayOrNull("RoleInfoList")?.forEach { el ->
            if (el.isJsonObject) {
                val o = el.asJsonObject
                val id = o.string("RoleId").ifBlank {
                    o.objectOrNull("RoleInfo")?.string("RoleId").orEmpty()
                }
                put(id, o.string("Content"))
            }
        }
        return map
    }

    private fun parseDossier(contentHtml: String): QidianDossier {
        val doc = Jsoup.parse(contentHtml)
        val lines = doc.select("p").map { it.text().replace('\u00a0', ' ').trim() }
            .filter { it.isNotBlank() }
        if (lines.isEmpty()) {
            val plain = doc.text().replace('\u00a0', ' ').trim()
            return if (plain.isBlank()) QidianDossier() else QidianDossier(summary = plain.take(160))
        }
        val headings = setOf(
            "所属势力", "称号", "能力", "居住地", "家世背景", "特殊身份", "背景",
            "性格", "高光时刻", "轶事", "装备", "简介", "外貌",
        )
        var personality = ""
        val summaryParts = ArrayList<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val heading = headings.firstOrNull { line == it || line.startsWith("$it：") || line.startsWith("$it:") }
            if (heading == null) {
                i++
                continue
            }
            val inlineValue = line.removePrefix(heading).trimStart('：', ':', ' ').trim()
            val value = inlineValue.ifBlank { lines.getOrNull(i + 1)?.takeIf { it !in headings }.orEmpty() }
            when (heading) {
                "性格" -> if (personality.isBlank()) personality = value.take(80)
                "高光时刻" -> Unit
                else -> if (value.isNotBlank() && summaryParts.size < 4) {
                    summaryParts.add("$heading：${value.take(60)}")
                }
            }
            i += if (inlineValue.isBlank() && value.isNotBlank()) 2 else 1
        }
        val summary = if (summaryParts.isEmpty()) {
            lines.filter { it !in headings }.joinToString(" ").take(160)
        } else {
            summaryParts.joinToString("；").take(200)
        }
        return QidianDossier(personality = personality, summary = summary)
    }

    private fun extractQidianBookId(bookUrl: String): String? {
        if (!bookUrl.contains("qidian.com", ignoreCase = true)) return null
        val patterns = listOf(
            Regex("""qidian\.com/(?:book|info|chapter)/(\d{5,})"""),
            Regex("""qidian\.com/\w+/(\d{5,})"""),
        )
        return patterns.firstNotNullOfOrNull { it.find(bookUrl)?.groupValues?.get(1) }
    }

    private fun searchQidianBookId(bookName: String, author: String): String? {
        if (bookName.isBlank()) return null
        val keyword = URLEncoder.encode(bookName.trim(), "UTF-8")
        val html = httpGet("https://m.qidian.com/soushu/$keyword.html")
        val data = pageData(html) ?: throw IOException("起点搜书页解析失败，可能被风控或改版")
        val records = data.objectOrNull("bookInfo")?.arrayOrNull("records") ?: return null
        data class Candidate(val bid: String, val name: String, val author: String)
        val candidates = records.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val o = el.asJsonObject
            val bid = o.string("bid").ifBlank { o.string("bookId") }
            val name = o.string("bName").trim()
            if (bid.isBlank() || name.isBlank()) null
            else Candidate(bid, name, o.string("bAuth").trim())
        }
        val targetName = normalizeName(bookName)
        val targetAuthor = author.trim()
        return candidates.firstOrNull {
            normalizeName(it.name) == targetName &&
                (targetAuthor.isBlank() || it.author == targetAuthor)
        }?.bid ?: candidates.firstOrNull {
            normalizeName(it.name) == targetName
        }?.bid ?: candidates.firstOrNull {
            normalizeName(it.name).contains(targetName) || targetName.contains(normalizeName(it.name))
        }?.bid
    }

    private fun normalizeName(raw: String): String =
        raw.lowercase().replace(Regex("[\\s\\p{Z}\\p{P}\\p{S}]"), "")

    private fun httpGet(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA_MOBILE)
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Referer", "https://m.qidian.com/")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("起点页面请求失败（HTTP ${response.code}）")
            return response.body?.string().orEmpty()
        }
    }

    private fun pageData(html: String): JsonObject? {
        val match = PAGE_CONTEXT.find(html) ?: return null
        val root = runCatching { JsonParser.parseString(match.groupValues[1]).asJsonObject }
            .getOrNull() ?: return null
        val pageContext = root.objectOrNull("pageContext") ?: return null
        return pageContext.objectOrNull("pageProps")?.objectOrNull("pageData")
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://") -> "https://${trimmed.removePrefix("http://")}"
            else -> trimmed
        }
    }

    private fun JsonObject.string(key: String): String {
        val el = get(key) ?: return ""
        return if (el.isJsonPrimitive) runCatching { el.asString }.getOrDefault("") else ""
    }

    private fun JsonObject.objectOrNull(key: String): JsonObject? {
        val el = get(key) ?: return null
        return if (el.isJsonObject) el.asJsonObject else null
    }

    private fun JsonObject.arrayOrNull(key: String): JsonArray? {
        val el = get(key) ?: return null
        return if (el.isJsonArray) el.asJsonArray else null
    }

    companion object {
        /**
         * 只有起点系书源的书才展示「起点角色」按钮并自动读取；
         * 番茄、飞卢、刺猬猫等其他平台的书不显示。
         */
        fun isQidianBook(originName: String?, originUrl: String?, bookUrl: String?): Boolean {
            val name = originName.orEmpty()
            val url = originUrl.orEmpty().lowercase()
            val bUrl = bookUrl.orEmpty().lowercase()
            if (bUrl.contains("qidian.com")) return true
            if (name.contains("起点") || url.contains("qidian") || url.contains("yuewen")) return true
            return false
        }

        private const val UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 12; BVL-AN16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/111.0.0.0 Mobile Safari/537.36"
        private val PAGE_CONTEXT =
            Regex("""vite-plugin-ssr_pageContext"\s+type="application/json">([\s\S]*?)</script>""")
    }
}
