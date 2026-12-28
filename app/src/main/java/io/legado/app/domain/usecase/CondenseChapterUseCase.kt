package io.legado.app.domain.usecase

import io.legado.app.data.entities.AiArtifact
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
import io.legado.app.utils.MD5Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * AI 浓缩灌水章节：按比例（30/50/70%）压缩章节正文，保留主线剧情与关键对白，
 * 只用于阅读页临时替换显示，不改原书文件/正文缓存。
 *
 * 结果缓存进 `ai_artifacts`（taskType=condense_chapter），同一章节原文 + 同一比例只生成一次。
 */
class CondenseChapterUseCase(
    private val aiProfileGateway: AiProfileGateway,
    private val aiTextGateway: AiTextGateway,
    private val aiArtifactGateway: AiArtifactGateway,
) {

    suspend fun findCached(
        bookUrl: String,
        chapterIndex: Int,
        ratioPercent: Int,
        contentHash: String,
    ): String? = withContext(Dispatchers.IO) {
        val prefix = promptPrefix(ratioPercent)
        aiArtifactGateway.getArtifactsByContentHash(
            bookUrl = bookUrl,
            chapterIndex = chapterIndex,
            taskType = AiTaskType.CONDENSE_CHAPTER,
            contentHash = contentHash,
            limit = 20,
        ).firstOrNull { artifact ->
            artifact.status == AiArtifact.STATUS_SUCCESS &&
                !artifact.output.isNullOrBlank() &&
                artifact.promptHash.startsWith(prefix)
        }?.output?.takeIf { it.isNotBlank() }
    }

    suspend fun condense(
        bookUrl: String,
        chapterIndex: Int,
        chapterTitle: String,
        ratioPercent: Int,
        plainText: String,
        contentHash: String,
        force: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val ratio = ratioPercent.coerceIn(10, 90)
        if (!force) {
            findCached(bookUrl, chapterIndex, ratio, contentHash)?.let { return@withContext it }
        }
        val preset = resolvePreset()
            ?: error("还没有配置 AI 模型，请先在「AI 设置」中添加文本模型并设为默认")
        val chunks = ContentChunker.chunk(plainText, MAX_CHARS_PER_CHUNK)
        if (chunks.isEmpty()) error("章节正文为空，无法浓缩")
        val systemPrompt = buildSystemPrompt(ratio)
        val outputs = ArrayList<String>(chunks.size)
        chunks.forEachIndexed { index, chunk ->
            val targetChars = (chunk.content.length * ratio / 100.0)
                .roundToInt()
                .coerceAtLeast(MIN_TARGET_CHARS)
            val output = generateChunk(
                preset = preset,
                systemPrompt = systemPrompt,
                chapterTitle = chapterTitle,
                ratioPercent = ratio,
                chunkText = chunk.content,
                chunkIndex = index + 1,
                chunkTotal = chunks.size,
                targetChars = targetChars,
            )
            outputs.add(output)
        }
        val merged = outputs.joinToString("\n\n").trim()
        if (merged.isBlank()) error("AI 返回了空内容")
        val now = System.currentTimeMillis()
        aiArtifactGateway.upsertArtifact(
            AiArtifact(
                id = "${bookUrl}_${chapterIndex}_${AiTaskType.CONDENSE_CHAPTER}_${ratio}_${contentHash}",
                taskType = AiTaskType.CONDENSE_CHAPTER,
                bookUrl = bookUrl,
                chapterIndex = chapterIndex,
                contentHash = contentHash,
                promptHash = promptHash(ratio, systemPrompt),
                modelProfileId = preset.model.id,
                status = AiArtifact.STATUS_SUCCESS,
                output = merged,
                createdAt = now,
                updatedAt = now,
            )
        )
        merged
    }

    private suspend fun generateChunk(
        preset: AiTaskPresetConfig,
        systemPrompt: String,
        chapterTitle: String,
        ratioPercent: Int,
        chunkText: String,
        chunkIndex: Int,
        chunkTotal: Int,
        targetChars: Int,
    ): String {
        val userContent = buildString {
            if (chapterTitle.isNotBlank()) {
                append("章节标题：").append(chapterTitle).append("\n\n")
            }
            append("浓缩目标：保留约 ").append(ratioPercent).append("%（约 ")
                .append(targetChars).append(" 字）\n\n")
            append("正文")
            if (chunkTotal > 1) append("（第 ").append(chunkIndex).append("/").append(chunkTotal).append(" 段）")
            append("：\n")
            append(chunkText)
        }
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
        aiProfileGateway.getTaskPreset(AiTaskType.CONDENSE_CHAPTER)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.SUMMARIZE_CHAPTER)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.CHAT)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.TRANSLATE_CHAPTER)

    private fun buildSystemPrompt(ratioPercent: Int): String = """
        你是一个小说章节精简助手。请把用户提供的章节正文浓缩到原文长度的约 ${ratioPercent}%。
        要求：
        1. 保留主线剧情、关键事件、因果逻辑、人物行动与关键对白，不要新增原文没有的情节或设定。
        2. 删除或压缩重复的环境描写、心理活动、灌水对白、拖沓过渡和可有可无的细节。
        3. 保留原文的叙事视角、人物称呼、专有名词与基本语气。
        4. 使用自然的小说正文段落，段落之间用换行分隔；不要输出章节标题、小标题、编号、要点列表、总结、说明或 Markdown 标记。
        5. 只输出浓缩后的正文本身。
    """.trimIndent()

    private fun promptPrefix(ratioPercent: Int): String = "condense_v1_r$ratioPercent|"

    private fun promptHash(ratioPercent: Int, systemPrompt: String): String =
        promptPrefix(ratioPercent) + MD5Utils.md5Encode(systemPrompt)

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
            "以下是浓缩后的正文：", "以下是浓缩后的正文:", "以下是浓缩后的章节：", "以下是浓缩后的章节:",
            "浓缩后的正文：", "浓缩后的正文:", "浓缩后的章节：", "浓缩后的章节:",
        )
        val trimmedStart = text.trimStart()
        prefixes.firstOrNull { trimmedStart.startsWith(it) }?.let { prefix ->
            text = trimmedStart.removePrefix(prefix).trimStart()
        }
        return text.trim()
    }

    companion object {
        private const val MAX_CHARS_PER_CHUNK = 8000
        private const val MIN_TARGET_CHARS = 120
        private const val DEFAULT_TEMPERATURE = 0.3f
    }
}
