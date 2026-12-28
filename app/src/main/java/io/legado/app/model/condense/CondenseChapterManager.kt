package io.legado.app.model.condense

import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.domain.usecase.CondenseChapterUseCase
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.utils.MD5Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.concurrent.ConcurrentHashMap

/**
 * AI 浓缩章节的显示与任务管理：
 * - [resolveForDisplay]：阅读页加载章节时调用；有缓存直接返回浓缩正文，
 *   无缓存且允许生成时在后台启动浓缩并返回 null（先显示原文，完成后由观察者替换显示）。
 * - 任务状态通过 [stateFlow] 暴露给阅读页 UI（状态胶囊/浓缩面板）。
 */
object CondenseChapterManager : KoinComponent {

    val SUPPORTED_RATIOS = setOf(30, 50, 70)
    private const val MAX_CACHED_TASKS = 32

    private val condenseChapterUseCase: CondenseChapterUseCase by inject()

    private data class CondenseKey(
        val bookUrl: String,
        val chapterIndex: Int,
        val ratioPercent: Int,
    )

    enum class Status { RUNNING, SUCCESS, FAILED }

    data class CondenseTaskState(
        val bookUrl: String,
        val chapterIndex: Int,
        val ratioPercent: Int,
        val status: Status,
        val originalChars: Int = 0,
        val condensedChars: Int = 0,
        val error: String? = null,
        val text: String? = null,
    )

    private val taskFlows = ConcurrentHashMap<CondenseKey, MutableStateFlow<CondenseTaskState>>()

    fun stateFlow(
        bookUrl: String,
        chapterIndex: Int,
        ratioPercent: Int,
    ): StateFlow<CondenseTaskState>? =
        taskFlows[CondenseKey(bookUrl, chapterIndex, ratioPercent)]

    /**
     * 解析当前章节应显示的浓缩内容。
     * @param baseContent 阅读页本来要显示的章节内容（原文，或翻译模式下的译文）
     * @return 有浓缩缓存时返回浓缩正文；否则返回 null（显示原文/原文译文）。
     */
    suspend fun resolveForDisplay(
        book: Book,
        chapter: BookChapter,
        ratioPercent: Int,
        baseContent: String,
        allowGenerate: Boolean,
    ): String? = withContext(Dispatchers.IO) {
        if (ratioPercent !in SUPPORTED_RATIOS || baseContent.isBlank()) return@withContext null
        val key = CondenseKey(book.bookUrl, chapter.index, ratioPercent)
        // 正在重新生成：不要返回旧缓存，让阅读页继续显示原文并等待新结果
        if (taskFlows[key]?.value?.status == Status.RUNNING) return@withContext null
        val plainText = extractPlainText(book, chapter, baseContent)
        if (plainText.isBlank()) return@withContext null
        val contentHash = MD5Utils.md5Encode(plainText)
        val cached = runCatching {
            condenseChapterUseCase.findCached(
                bookUrl = book.bookUrl,
                chapterIndex = chapter.index,
                ratioPercent = ratioPercent,
                contentHash = contentHash,
            )
        }.getOrNull()
        if (!cached.isNullOrBlank()) {
            publish(
                CondenseTaskState(
                    bookUrl = book.bookUrl,
                    chapterIndex = chapter.index,
                    ratioPercent = ratioPercent,
                    status = Status.SUCCESS,
                    originalChars = plainText.length,
                    condensedChars = cached.length,
                    text = cached,
                )
            )
            return@withContext cached
        }
        if (allowGenerate) {
            startInternal(book, chapter, ratioPercent, plainText, contentHash, force = false)
        }
        null
    }

    /**
     * 强制重新生成当前章节（忽略已有缓存，完成后覆盖缓存）。
     * 立即发布 RUNNING 状态；调用方随后重载章节以挂上观察者。
     */
    fun retry(book: Book, chapter: BookChapter, ratioPercent: Int): Boolean {
        if (ratioPercent !in SUPPORTED_RATIOS) return false
        val key = CondenseKey(book.bookUrl, chapter.index, ratioPercent)
        val running = CondenseTaskState(
            bookUrl = book.bookUrl,
            chapterIndex = chapter.index,
            ratioPercent = ratioPercent,
            status = Status.RUNNING,
        )
        val flow = taskFlows[key]?.also { it.value = running } ?: MutableStateFlow(running).also {
            taskFlows[key] = it
        }
        trimFlows()
        Coroutine.async {
            try {
                val raw = BookHelp.getContent(book, chapter) ?: error("章节内容尚未加载")
                val plainText = withContext(Dispatchers.IO) { extractPlainText(book, chapter, raw) }
                if (plainText.isBlank()) error("章节正文为空，无法浓缩")
                val contentHash = MD5Utils.md5Encode(plainText)
                flow.value = running.copy(originalChars = plainText.length)
                executeGeneration(book, chapter, ratioPercent, plainText, contentHash, flow, force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                flow.value = running.copy(
                    status = Status.FAILED,
                    error = e.localizedMessage ?: "AI 浓缩失败",
                )
            }
        }
        return true
    }

    @Synchronized
    private fun startInternal(
        book: Book,
        chapter: BookChapter,
        ratioPercent: Int,
        plainText: String,
        contentHash: String,
        force: Boolean,
    ): StateFlow<CondenseTaskState> {
        val key = CondenseKey(book.bookUrl, chapter.index, ratioPercent)
        taskFlows[key]?.let { existing ->
            val current = existing.value
            if (current.status == Status.RUNNING) return existing
            if (!force && current.status == Status.SUCCESS) return existing
        }
        val flow = MutableStateFlow(
            CondenseTaskState(
                bookUrl = book.bookUrl,
                chapterIndex = chapter.index,
                ratioPercent = ratioPercent,
                status = Status.RUNNING,
                originalChars = plainText.length,
            )
        )
        taskFlows[key] = flow
        trimFlows()
        Coroutine.async {
            executeGeneration(book, chapter, ratioPercent, plainText, contentHash, flow, force)
        }
        return flow
    }

    private suspend fun executeGeneration(
        book: Book,
        chapter: BookChapter,
        ratioPercent: Int,
        plainText: String,
        contentHash: String,
        flow: MutableStateFlow<CondenseTaskState>,
        force: Boolean,
    ) {
        try {
            val text = condenseChapterUseCase.condense(
                bookUrl = book.bookUrl,
                chapterIndex = chapter.index,
                chapterTitle = chapter.title,
                ratioPercent = ratioPercent,
                plainText = plainText,
                contentHash = contentHash,
                force = force,
            )
            flow.value = CondenseTaskState(
                bookUrl = book.bookUrl,
                chapterIndex = chapter.index,
                ratioPercent = ratioPercent,
                status = Status.SUCCESS,
                originalChars = plainText.length,
                condensedChars = text.length,
                text = text,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            flow.value = CondenseTaskState(
                bookUrl = book.bookUrl,
                chapterIndex = chapter.index,
                ratioPercent = ratioPercent,
                status = Status.FAILED,
                originalChars = plainText.length,
                error = e.localizedMessage ?: "AI 浓缩失败",
            )
        }
    }

    private fun publish(state: CondenseTaskState) {
        val key = CondenseKey(state.bookUrl, state.chapterIndex, state.ratioPercent)
        val existing = taskFlows[key]
        if (existing != null) {
            existing.value = state
        } else {
            taskFlows[key] = MutableStateFlow(state)
            trimFlows()
        }
    }

    private fun trimFlows() {
        if (taskFlows.size <= MAX_CACHED_TASKS) return
        val removable = taskFlows.entries
            .filter { it.value.value.status != Status.RUNNING }
            .take(taskFlows.size - MAX_CACHED_TASKS)
        removable.forEach { taskFlows.remove(it.key, it.value) }
    }

    private fun extractPlainText(book: Book, chapter: BookChapter, raw: String): String =
        runCatching {
            ContentProcessor.get(book).getContent(
                book = book,
                chapter = chapter,
                content = raw,
                includeTitle = false,
                useReplace = false,
                chineseConvert = false,
                reSegment = false,
            ).toString()
        }.getOrDefault(raw)
}
