package io.legado.app.ui.book.summary

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.legado.app.data.entities.Book
import io.legado.app.data.repository.BookRepository
import io.legado.app.domain.model.BookTimeline
import io.legado.app.domain.usecase.GenerateBookTimelineUseCase
import io.legado.app.help.book.isLocal
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BookSummaryUiState(
    val bookUrl: String,
    val bookName: String = "",
    val author: String = "",
    val isLocal: Boolean = false,
    val chapterCount: Int = 0,
    val loading: Boolean = true,
    val generating: Boolean = false,
    val progress: String = "",
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val timeline: BookTimeline? = null,
    val error: String? = null,
)

/**
 * 全本总结页面状态：本地书首次进入若无缓存会自动开始生成；有缓存直接展示。
 * 「重新生成」= force 从头生成（不复用块缓存）。
 */
class BookSummaryViewModel(
    private val bookUrl: String,
    private val generateBookTimeline: GenerateBookTimelineUseCase,
    private val bookRepository: BookRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(BookSummaryUiState(bookUrl = bookUrl))
    val state = _state.asStateFlow()

    private var book: Book? = null
    private var job: Job? = null

    init {
        android.util.Log.d("WBSummary", "vm init bookUrl=" + bookUrl)
        load()
    }

    private fun load() {
        viewModelScope.launch {
            val b = runCatching { bookRepository.getBook(bookUrl) }.getOrNull()
            book = b
            val chapters = runCatching { bookRepository.getChapters(bookUrl) }.getOrDefault(emptyList())
            val local = b?.isLocal == true
            val cached = if (local) {
                runCatching { generateBookTimeline.loadCached(bookUrl) }.getOrNull()
            } else {
                null
            }
            _state.update {
                it.copy(
                    bookName = b?.name.orEmpty(),
                    author = b?.author.orEmpty(),
                    isLocal = local,
                    chapterCount = chapters.count { ch -> !ch.isVolume },
                    loading = false,
                    timeline = cached,
                )
            }
            when {
                b == null -> _state.update { it.copy(error = "找不到这本书") }
                !local -> _state.update { it.copy(error = "全本总结仅支持本地 EPUB / TXT 书籍") }
                cached == null -> startGenerate(force = false)
            }
        }
    }

    /** 重新生成：忽略已有结果与块缓存，从头分析。 */
    fun regenerate() {
        if (_state.value.generating) return
        startGenerate(force = true)
    }

    /** 失败后重试：已有缓存时同样强制重来。 */
    fun retry() {
        if (_state.value.generating) return
        startGenerate(force = _state.value.timeline != null)
    }

    private fun startGenerate(force: Boolean) {
        if (job?.isActive == true) return
        val b = book ?: return
        if (!b.isLocal) return
        job = viewModelScope.launch {
            _state.update {
                it.copy(
                    generating = true,
                    error = null,
                    progress = "准备中…",
                    progressDone = 0,
                    progressTotal = 0,
                )
            }
            val result = runCatching {
                generateBookTimeline.generate(b, force = force) { p ->
                    _state.update { cur ->
                        cur.copy(
                            progress = p.stage,
                            progressDone = p.done,
                            progressTotal = p.total,
                        )
                    }
                }
            }
            result.onSuccess { timeline ->
                _state.update { it.copy(generating = false, timeline = timeline, error = null) }
            }.onFailure { e ->
                _state.update {
                    it.copy(
                        generating = false,
                        error = e.message?.takeIf { m -> m.isNotBlank() } ?: "生成失败，请重试",
                    )
                }
            }
        }
    }
}
