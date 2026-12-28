package io.legado.app.domain.usecase

import io.legado.app.data.dao.BookSourceDao
import io.legado.app.data.entities.AiArtifact
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.repository.BookRepository
import io.legado.app.domain.gateway.AiArtifactGateway
import io.legado.app.domain.gateway.AiProfileGateway
import io.legado.app.domain.gateway.AiStreamEvent
import io.legado.app.domain.gateway.AiTextGateway
import io.legado.app.domain.model.AiGenerateRequest
import io.legado.app.domain.model.AiMessage
import io.legado.app.domain.model.AiMessageRole
import io.legado.app.domain.model.AiTaskPresetConfig
import io.legado.app.domain.model.AiTaskType
import io.legado.app.domain.model.ContentChunker
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.model.webBook.WebBook
import io.legado.app.utils.MD5Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * AI 前情回顾：回顾当前章之前「最近读过的」若干章节（窗口回看，最多 [WINDOW_CHAPTERS] 章），
 * 帮助读者在隔了很久重新打开书时快速回忆前面的剧情。
 *
 * 增量缓存：每本书只保留一条 `ai_artifacts`（taskType=recap，chapterIndex=已覆盖到的最大章节下标）。
 * - 已缓存覆盖到当前章前一章或更后：直接复用缓存，不再调用模型。
 * - 已缓存的最后一章在本次窗口内：只总结新增章节，再与旧回顾合并成新的完整回顾并覆盖缓存。
 * - 缓存过期或 force=true：重新生成当前窗口。
 *
 * 章节正文优先读本地缓存；网络书缺少缓存时按上限 [MAX_ONLINE_FETCH] 尝试在线拉取。
 */
class GenerateBookRecapUseCase(
    private val aiProfileGateway: AiProfileGateway,
    private val aiTextGateway: AiTextGateway,
    private val aiArtifactGateway: AiArtifactGateway,
    private val bookRepository: BookRepository,
    private val bookSourceDao: BookSourceDao,
) {

    data class RecapResult(
        val text: String,
        /** 回顾覆盖的起始章节下标（含）。 */
        val coveredFrom: Int,
        /** 回顾覆盖的结束章节下标（含）。 */
        val coveredTo: Int,
        /** 是否在已有回顾基础上增量合并得到。 */
        val incremental: Boolean,
        /** 是否直接命中缓存、本次没有调用模型。 */
        val reusedCache: Boolean,
    )

    suspend fun generate(
        book: Book,
        currentChapterIndex: Int,
        force: Boolean = false,
        onProgress: (String) -> Unit = {},
    ): RecapResult = withContext(Dispatchers.IO) {
        if (currentChapterIndex <= 0) error("当前是第一章，暂无前情可回顾")
        val targetCoveredTo = currentChapterIndex - 1
        val windowStart = (targetCoveredTo + 1 - WINDOW_CHAPTERS).coerceAtLeast(0)

        val artifacts = runCatching {
            aiArtifactGateway.observeBookArtifacts(book.bookUrl, AiTaskType.RECAP).first()
        }.getOrDefault(emptyList())
        val cached = artifacts
            .filter {
                it.status == AiArtifact.STATUS_SUCCESS &&
                    !it.output.isNullOrBlank() &&
                    it.chapterIndex != null
            }
            .maxByOrNull { it.chapterIndex ?: -1 }

        if (!force && cached != null && (cached.chapterIndex ?: -1) >= targetCoveredTo) {
            val cachedIndex = cached.chapterIndex ?: targetCoveredTo
            return@withContext RecapResult(
                text = cached.output.orEmpty(),
                coveredFrom = (cachedIndex + 1 - WINDOW_CHAPTERS).coerceAtLeast(0),
                coveredTo = cachedIndex,
                incremental = false,
                reusedCache = true,
            )
        }

        val preset = resolvePreset()
            ?: error("还没有配置 AI 模型，请先在「AI 设置」中添加文本模型并设为默认")

        val cachedIndex = cached?.chapterIndex ?: -1
        // 缓存最后一章仍在本次回看窗口内（或刚好在窗口前一位）：增量合并
        val canIncremental = !force && cached != null &&
            cachedIndex in (windowStart - 1) until targetCoveredTo
        val startIndex = if (canIncremental) cachedIndex + 1 else windowStart
        val previousRecap = if (canIncremental) cached?.output.orEmpty() else ""
        val previousFrom = if (canIncremental) {
            (cachedIndex + 1 - WINDOW_CHAPTERS).coerceAtLeast(0)
        } else {
            startIndex
        }

        val allChapters = bookRepository.getChapters(book.bookUrl)
        val chapterByIndex = allChapters.associateBy { it.index }
        val chapters = allChapters
            .filter { !it.isVolume && it.index in startIndex..targetCoveredTo }
            .sortedBy { it.index }
        if (chapters.isEmpty()) error("前面章节正文尚未缓存，无法生成前情回顾")

        val source = if (book.isLocal) {
            null
        } else {
            runCatching { bookSourceDao.getBookSource(book.origin) }.getOrNull()
        }
        var onlineFetched = 0
        onProgress("正在读取前面的章节…")
        val sections = ArrayList<String>(chapters.size)
        chapters.forEachIndexed { i, chapter ->
            var plain = readPlainContent(book, chapter)
            if (plain.isBlank() && source != null && onlineFetched < MAX_ONLINE_FETCH) {
                onlineFetched++
                onProgress("正在读取第 ${chapter.index + 1} 章（${i + 1}/${chapters.size}）…")
                plain = fetchOnlineContent(book, chapter, source, chapterByIndex)
            }
            if (plain.isBlank()) return@forEachIndexed
            val title = chapter.title.trim().ifBlank { "第 ${chapter.index + 1} 章" }
            sections.add("$title\n$plain")
        }
        if (sections.isEmpty()) error("前面章节正文尚未缓存，无法生成前情回顾")

        val chunks = ContentChunker.chunk(sections.joinToString("\n\n"), MAX_CHARS_PER_CHUNK)
            .map { it.content }
            .filter { it.isNotBlank() }
        if (chunks.isEmpty()) error("前面章节正文为空，无法生成前情回顾")

        val rangeLabel = chapterRangeLabel(chapters.first().index, chapters.last().index)
        val chunkSummaries = ArrayList<String>(chunks.size)
        chunks.forEachIndexed { index, chunk ->
            onProgress("正在总结 $rangeLabel（${index + 1}/${chunks.size}）…")
            val summary = generateText(
                preset = preset,
                systemPrompt = CHUNK_SYSTEM_PROMPT,
                userContent = "以下是 $rangeLabel 的内容片段（${index + 1}/${chunks.size}）：\n\n$chunk",
            )
            chunkSummaries.add(summary)
        }

        onProgress("正在生成前情回顾…")
        val mergeInput = buildString {
            if (previousRecap.isNotBlank()) {
                append("已有的前情回顾（截至第 ${cachedIndex + 1} 章）：\n")
                append(previousRecap.trim())
                append("\n\n")
            }
            append("新增章节的剧情要点（$rangeLabel）：\n")
            append(chunkSummaries.joinToString("\n\n"))
            append("\n\n请据此写一份完整的、最新的前情回顾。")
        }
        val finalText = generateText(
            preset = preset,
            systemPrompt = MERGE_SYSTEM_PROMPT,
            userContent = mergeInput,
        )

        val now = System.currentTimeMillis()
        val contentHash = MD5Utils.md5Encode(
            "recap_v1|$targetCoveredTo|" + MD5Utils.md5Encode(chunkSummaries.joinToString("|"))
        )
        aiArtifactGateway.upsertArtifact(
            AiArtifact(
                id = "${book.bookUrl}_${AiTaskType.RECAP}",
                taskType = AiTaskType.RECAP,
                bookUrl = book.bookUrl,
                chapterIndex = targetCoveredTo,
                contentHash = contentHash,
                promptHash = PROMPT_VERSION + MD5Utils.md5Encode(CHUNK_SYSTEM_PROMPT + MERGE_SYSTEM_PROMPT),
                modelProfileId = preset.model.id,
                status = AiArtifact.STATUS_SUCCESS,
                output = finalText,
                createdAt = cached?.createdAt ?: now,
                updatedAt = now,
            )
        )
        RecapResult(
            text = finalText,
            coveredFrom = previousFrom,
            coveredTo = targetCoveredTo,
            incremental = previousRecap.isNotBlank(),
            reusedCache = false,
        )
    }

    private fun chapterRangeLabel(fromIndex: Int, toIndex: Int): String =
        if (fromIndex == toIndex) "第 ${fromIndex + 1} 章" else "第 ${fromIndex + 1}-${toIndex + 1} 章"

    private suspend fun readPlainContent(book: Book, chapter: BookChapter): String {
        val raw = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
        if (raw.isNullOrBlank()) return ""
        return runCatching {
            ContentProcessor.get(book).getContent(
                book = book,
                chapter = chapter,
                content = raw,
                includeTitle = false,
                useReplace = false,
                chineseConvert = false,
                reSegment = false,
            ).toString()
        }.getOrDefault(raw).trim()
    }

    private suspend fun fetchOnlineContent(
        book: Book,
        chapter: BookChapter,
        source: BookSource,
        chapterByIndex: Map<Int, BookChapter>,
    ): String {
        val nextChapterUrl = chapterByIndex[chapter.index + 1]?.url
        val raw = runCatching {
            WebBook.getContentAwait(
                bookSource = source,
                book = book,
                bookChapter = chapter,
                nextChapterUrl = nextChapterUrl,
                needSave = true,
            )
        }.getOrNull()
        if (raw.isNullOrBlank()) return ""
        return runCatching {
            ContentProcessor.get(book).getContent(
                book = book,
                chapter = chapter,
                content = raw,
                includeTitle = false,
                useReplace = false,
                chineseConvert = false,
                reSegment = false,
            ).toString()
        }.getOrDefault(raw).trim()
    }

    private suspend fun generateText(
        preset: AiTaskPresetConfig,
        systemPrompt: String,
        userContent: String,
    ): String {
        val request = AiGenerateRequest(
            model = preset.model,
            messages = listOf(
                AiMessage(AiMessageRole.SYSTEM, systemPrompt),
                AiMessage(AiMessageRole.USER, userContent),
            ),
            params = preset.params.copy(
                temperature = preset.params.temperature ?: DEFAULT_TEMPERATURE,
            ),
        )
        val response = StringBuilder()
        aiTextGateway.generateStream(request).collect { event ->
            if (event is AiStreamEvent.Content) {
                response.append(event.text)
            }
        }
        val cleaned = cleanOutput(response.toString())
        if (cleaned.isBlank()) error("AI 返回了空内容")
        return cleaned
    }

    private suspend fun resolvePreset(): AiTaskPresetConfig? =
        aiProfileGateway.getTaskPreset(AiTaskType.RECAP)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.SUMMARIZE_CHAPTER)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.CHAT)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.TRANSLATE_CHAPTER)

    private fun cleanOutput(raw: String): String {
        var text = raw.trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```")
            val firstLineEnd = text.indexOf('\n')
            if (firstLineEnd in 0..12) {
                text = text.substring(firstLineEnd + 1)
            } else {
                text = text.removePrefix("text").removePrefix("markdown")
            }
            if (text.trimEnd().endsWith("```")) {
                text = text.trimEnd().removeSuffix("```")
            }
        }
        val prefixes = listOf(
            "前情回顾：", "前情回顾:",
            "以下是前情回顾：", "以下是前情回顾:",
            "## 前情回顾\n", "## 前情回顾\r\n", "# 前情回顾\n", "# 前情回顾\r\n",
            "**前情回顾**\n", "**前情回顾**",
        )
        var trimmed = text.trimStart()
        prefixes.firstOrNull { trimmed.startsWith(it) }?.let { prefix ->
            trimmed = trimmed.removePrefix(prefix).trimStart()
        }
        return trimmed.trim()
    }

    companion object {
        /** 回顾窗口：当前章之前最多回看多少章。 */
        private const val WINDOW_CHAPTERS = 12
        private const val MAX_CHARS_PER_CHUNK = 8000
        /** 一次生成里最多在线补拉多少章缺失的正文。 */
        private const val MAX_ONLINE_FETCH = 6
        private const val DEFAULT_TEMPERATURE = 0.3f
        private const val PROMPT_VERSION = "recap_v1|"

        private val CHUNK_SYSTEM_PROMPT = """
            你是一个小说剧情整理助手。请阅读用户提供的小说章节内容片段，提炼出对「前情回顾」有用的剧情要点。
            要求：
            1. 按时间顺序列出主要事件、人物行动与关系变化、重要冲突与尚未解决的伏笔、关键设定或物品。
            2. 只依据用户提供的文本，不要编造或推测原文没有的情节。
            3. 使用与原文相同的语言，每条简洁明确，不要输出标题、Markdown 标记或多余说明。
        """.trimIndent()

        private val MERGE_SYSTEM_PROMPT = """
            你是一个小说前情回顾助手。请根据已有前情回顾（如果有）和新增章节的剧情要点，写一段连贯、简洁的前情回顾，帮助读者在隔了一段时间后快速回忆起之前的剧情。
            要求：
            1. 只依据用户提供的内容，不要新增、猜测情节，也不要提及未提供的后续内容。
            2. 按剧情发展顺序组织，突出主线事件、主要人物与当前局势、尚未解决的冲突或伏笔。
            3. 控制在 200-400 字左右，使用自然段落；不要输出标题、Markdown 标记，也不要加「前情回顾：」之类的前缀。
            4. 使用与章节内容相同的语言，只输出回顾正文本身。
        """.trimIndent()
    }
}
