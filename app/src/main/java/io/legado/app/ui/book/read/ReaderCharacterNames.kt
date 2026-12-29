package io.legado.app.ui.book.read

import io.legado.app.R
import io.legado.app.data.entities.BookCharacterProfile
import io.legado.app.feature.reader.core.model.ReaderCharacterMark
import io.legado.app.feature.reader.core.model.ReaderElement
import io.legado.app.feature.reader.core.model.ReaderPage
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray

/**
 * 正文角色名匹配用的条目：档案 id + 名字/别名（长词优先命中，避免“韩立”被“韩”抢走）。
 */
data class ReaderCharacterNameEntry(
    val id: String,
    val name: String,
    /** 名字 + 别名，去空去重，按长度降序。 */
    val terms: List<String>,
    val isLead: Boolean,
    val role: String,
)

fun BookCharacterProfile.characterAliases(): List<String> =
    GSON.fromJsonArray<String>(aliasesJson).getOrNull().orEmpty()
        .map(String::trim)
        .filter(String::isNotEmpty)

fun BookCharacterProfile.characterTags(): List<String> =
    GSON.fromJsonArray<String>(tagsJson).getOrNull().orEmpty()
        .map(String::trim)
        .filter(String::isNotBlank)

/** 角色属性行（traitsJson）：老数据迁移后是空串，解析失败按空列表处理。 */
fun BookCharacterProfile.characterTraits(): List<String> =
    GSON.fromJsonArray<String>(traitsJson).getOrNull().orEmpty()
        .map(String::trim)
        .filter(String::isNotBlank)

fun BookCharacterProfile.isLeadRole(): Boolean =
    role == BookCharacterProfile.ROLE_MALE_LEAD || role == BookCharacterProfile.ROLE_FEMALE_LEAD

/** 角色定位文案：男主/女主/男配/女配，未知返回空串。 */
fun BookCharacterProfile.roleLabelRes(): Int? = when (role) {
    BookCharacterProfile.ROLE_MALE_LEAD -> R.string.role_male_lead
    BookCharacterProfile.ROLE_FEMALE_LEAD -> R.string.role_female_lead
    BookCharacterProfile.ROLE_MALE_SUPPORTING -> R.string.role_male_supporting
    BookCharacterProfile.ROLE_FEMALE_SUPPORTING -> R.string.role_female_supporting
    else -> null
}

/** 单字名不参与正文匹配（误命中太多）；别名同样要求至少 2 个字。 */
fun buildCharacterNameEntries(profiles: List<BookCharacterProfile>): List<ReaderCharacterNameEntry> =
    profiles.asSequence()
        .filter {
            it.name.isNotBlank() &&
                it.status != BookCharacterProfile.STATUS_DISABLED &&
                it.status != BookCharacterProfile.STATUS_DELETED
        }
        .map { profile ->
            val terms = (listOf(profile.name.trim()) + profile.characterAliases())
                .filter { it.length >= 2 }
                .distinct()
                .sortedByDescending { it.length }
            ReaderCharacterNameEntry(
                id = profile.id,
                name = profile.name.trim(),
                terms = terms,
                isLead = profile.isLeadRole(),
                role = profile.role,
            )
        }
        .filter { it.terms.isNotEmpty() }
        .sortedByDescending { it.name.length }
        .toList()

/**
 * 在一页的正文元素里找出角色名/别名命中的字符区间（章节字符位置闭区间）。
 *
 * 只看正文文字（emphasized = 标题不算），并且要求命中串在页内连续、同段落：
 * 跨段拼接时插入分隔符，位置不连续的匹配直接丢弃。重叠时先到先得（词条按长度降序）。
 */
fun computeCharacterMarks(
    page: ReaderPage,
    entries: List<ReaderCharacterNameEntry>,
    maxMarks: Int = 80,
): List<ReaderCharacterMark> {
    if (entries.isEmpty()) return emptyList()
    val textElements = page.elements.filterIsInstance<ReaderElement.Text>().filter { !it.emphasized }
    if (textElements.isEmpty()) return emptyList()

    val text = StringBuilder()
    val posByIndex = ArrayList<Int>(textElements.size * 2)
    var lastParagraph = Int.MIN_VALUE
    for (el in textElements) {
        val value = el.value
        if (value.isEmpty()) continue
        if (el.paragraphIndex != lastParagraph && text.isNotEmpty()) {
            // 段落之间断开，任何名字都不能跨段拼出来
            text.append('\u0000')
            posByIndex.add(-1)
        }
        lastParagraph = el.paragraphIndex
        for (i in value.indices) {
            text.append(value[i])
            posByIndex.add(el.chapterPosition + i)
        }
    }
    val pageText = text.toString()
    if (pageText.isEmpty()) return emptyList()

    val taken = BooleanArray(pageText.length)
    val marks = ArrayList<ReaderCharacterMark>()
    for (entry in entries) {
        for (term in entry.terms) {
            var from = 0
            while (true) {
                val idx = pageText.indexOf(term, from)
                if (idx < 0) break
                var free = true
                for (k in idx until idx + term.length) {
                    if (taken[k]) {
                        free = false
                        break
                    }
                }
                if (free) {
                    var continuous = true
                    var prev = posByIndex[idx]
                    for (k in idx until idx + term.length) {
                        val pos = posByIndex[k]
                        if (pos < 0 || (k > idx && pos != prev + 1)) {
                            continuous = false
                            break
                        }
                        prev = pos
                    }
                    if (continuous) {
                        for (k in idx until idx + term.length) taken[k] = true
                        marks.add(
                            ReaderCharacterMark(
                                start = posByIndex[idx],
                                end = posByIndex[idx + term.length - 1],
                                characterId = entry.id,
                            )
                        )
                        if (marks.size >= maxMarks) return marks.sortedBy { it.start }
                    }
                }
                from = idx + 1
            }
        }
    }
    return marks.sortedBy { it.start }
}

private const val SELECTION_TRIM_CHARS = "「」『』“”\"'《》〈〉()（）[]【】，。！？、；：…—"

/**
 * 长按选中的文字 → 角色档案：先整串精确命中名字/别名；否则取选区里包含的最长名字（如“韩立说道”）。
 */
fun findCharacterForSelection(
    entries: List<ReaderCharacterNameEntry>,
    raw: String,
): ReaderCharacterNameEntry? {
    val clean = raw.trim().trim { it.isWhitespace() || it in SELECTION_TRIM_CHARS }
    if (clean.isEmpty()) return null
    entries.firstOrNull { entry -> entry.terms.any { it == clean } }?.let { return it }
    var best: ReaderCharacterNameEntry? = null
    var bestLen = 0
    for (entry in entries) {
        for (term in entry.terms) {
            if (term.length > bestLen && clean.contains(term)) {
                best = entry
                bestLen = term.length
            }
        }
    }
    return best
}
