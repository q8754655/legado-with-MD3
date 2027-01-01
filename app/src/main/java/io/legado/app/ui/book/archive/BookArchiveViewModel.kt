package io.legado.app.ui.book.archive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.legado.app.data.entities.Book
import io.legado.app.data.repository.BookRepository
import io.legado.app.domain.model.BookArchive
import io.legado.app.domain.usecase.GenerateBookArchiveUseCase
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfigStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BookArchiveUiState(
    val bookUrl: String,
    val bookName: String = "",
    val author: String = "",
    val isLocal: Boolean = false,
    val totalChapters: Int = 0,
    /** 当前读到第几章（1-based） */
    val readChapter: Int = 1,
    val loading: Boolean = true,
    val generating: Boolean = false,
    val progress: String = "",
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val archive: BookArchive? = null,
    val error: String? = null,
    val notice: String? = null,
    val tab: Int = 0,
    /** -1 = 当前/最新阶段 */
    val stageIndex: Int = -1,
    /** -1 = 按主题语义自动选头像框；>=0 用户手动循环后的款式 */
    val frameStyle: Int = -1,
    /** -1 = 按题材自动选面板（战斗文装备栏 / 都市文随身面板 / 悬疑线索面板）；0 = 装备栏；1 = 随身面板；2 = 线索面板 */
    val modeStyle: Int = -1,
    val selectedChar: String? = null,
    /** 0 阶段卡（P1） / 1 流水（P3） */
    val charMode: Int = 0,
    /** 0 关系图（R1） / 1 清单（R2） */
    val relMode: Int = 0,
    val relCenter: String? = null,
)

/**
 * 伴读档案页面状态。
 *  - 首次进入：没有档案 → 自动分析到「已读章节」（不足 10 章则先分析第一块）；
 *  - 已有档案且落后于阅读进度 → 自动补齐到已读（M1 边读边总结的页面侧）；
 *  - 「补全到最新」= 增量分析整本；「重新生成」= 忽略块缓存重跑整本。
 */
class BookArchiveViewModel(
    private val bookUrl: String,
    private val useCase: GenerateBookArchiveUseCase,
    private val bookRepository: BookRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(BookArchiveUiState(bookUrl = bookUrl))
    val state = _state.asStateFlow()

    private var book: Book? = null
    private var job: Job? = null

    /** 主角框款式按书持久化（每本书独立），默认 -1 = 按主题语义自动挑。 */
    private fun framePrefKey(): String = "archive_frame_" + bookUrl.hashCode().toString(16)

    private fun savedFrame(): Int = runCatching {
        AppConfigStore.getInt(framePrefKey()) ?: -1
    }.getOrDefault(-1)

    private fun saveFrame(style: Int) {
        runCatching { AppConfigStore.putInt(framePrefKey(), style) }
    }

    /** 面板皮肤按书持久化：-1 自动（按题材判定），0 装备栏，1 随身面板。 */
    private fun modePrefKey(): String = "archive_mode_" + bookUrl.hashCode().toString(16)

    private fun savedMode(): Int = runCatching {
        AppConfigStore.getInt(modePrefKey()) ?: -1
    }.getOrDefault(-1)

    private fun saveMode(style: Int) {
        runCatching { AppConfigStore.putInt(modePrefKey(), style) }
    }

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            val b = runCatching { bookRepository.getBook(bookUrl) }.getOrNull()
            book = b
            val chapters = runCatching { bookRepository.getChapters(bookUrl) }.getOrDefault(emptyList())
            val local = b?.isLocal == true
            val total = chapters.count { !it.isVolume }
            val readCh = ((b?.durChapterIndex ?: 0) + 1).coerceAtLeast(1)
            val cached = if (local) runCatching { useCase.loadCached(bookUrl) }.getOrNull() else null
            val frame = savedFrame()
            val mode = savedMode()
            _state.update {
                it.copy(
                    bookName = b?.name.orEmpty(),
                    author = b?.author.orEmpty(),
                    isLocal = local,
                    totalChapters = total,
                    readChapter = readCh,
                    loading = false,
                    archive = cached,
                    frameStyle = frame,
                    modeStyle = mode,
                )
            }
            when {
                b == null -> _state.update { it.copy(error = "找不到这本书") }
                !local -> _state.update { it.copy(error = "伴读档案仅支持本地 EPUB / TXT 书籍") }
                cached == null -> startGenerate(upTo = maxOf(readCh, 10), force = false)
                cached.analyzedTo < readCh -> startGenerate(upTo = readCh, force = false)
            }
        }
    }

    /** 补全到最新：增量分析整本（吃块缓存，只补没分析过的块）。 */
    fun refreshAll() {
        if (_state.value.generating) return
        startGenerate(upTo = Int.MAX_VALUE, force = false)
    }

    /** 重新生成：忽略块缓存，整本重跑。 */
    fun regenerate() {
        if (_state.value.generating) return
        startGenerate(upTo = Int.MAX_VALUE, force = true)
    }

    /** 重分析本阶段：只强制重抽当前阶段覆盖的块，其余块仍吃缓存。 */
    fun regenerateStage() {
        if (_state.value.generating) return
        val s = _state.value
        val arc = s.archive ?: return
        if (arc.stages.isEmpty()) return
        val idx = if (s.stageIndex in arc.stages.indices) s.stageIndex else arc.stages.lastIndex
        val st = arc.stages.getOrNull(idx) ?: return
        if (st.from <= 0 || st.to < st.from) return
        startGenerate(upTo = Int.MAX_VALUE, force = false, forceRange = st.from..st.to)
    }

    fun retry() {
        if (_state.value.generating) return
        val s = _state.value
        if (s.archive != null) startGenerate(upTo = Int.MAX_VALUE, force = false)
        else startGenerate(upTo = maxOf(s.readChapter, 10), force = false)
    }

    private fun startGenerate(upTo: Int, force: Boolean, forceRange: IntRange? = null) {
        if (job?.isActive == true) return
        val b = book ?: return
        if (!b.isLocal) return
        job = viewModelScope.launch {
            _state.update {
                it.copy(
                    generating = true,
                    error = null,
                    notice = null,
                    progress = "准备中…",
                    progressDone = 0,
                    progressTotal = 0,
                )
            }
            val result = runCatching {
                useCase.generate(b, upTo = upTo, force = force, forceRange = forceRange) { p ->
                    _state.update { cur ->
                        cur.copy(progress = p.stage, progressDone = p.done, progressTotal = p.total)
                    }
                }
            }
            result.onSuccess { arc ->
                _state.update {
                    it.copy(
                        generating = false,
                        archive = arc,
                        stageIndex = -1,
                        error = null,
                        notice = null,
                        progress = "",
                    )
                }
            }.onFailure { e ->
                val msg = e.message?.takeIf { m -> m.isNotBlank() } ?: "分析失败，请重试"
                val partial = runCatching { useCase.loadCached(bookUrl) }.getOrNull()
                _state.update { s ->
                    val hasData = (partial ?: s.archive) != null
                    s.copy(
                        generating = false,
                        archive = partial ?: s.archive,
                        progress = "",
                        error = if (hasData) null else msg,
                        notice = if (hasData) msg else null,
                    )
                }
            }
        }
    }

    fun selectTab(tab: Int) = _state.update { it.copy(tab = tab) }

    fun selectStage(index: Int) = _state.update {
        it.copy(stageIndex = index, relCenter = null)
    }

    fun cycleFrame() {
        val s = _state.value
        val n = s.archive?.let { effectiveFrame(s, it) } ?: 0
        val next = (n + 1) % FRAME_COUNT
        saveFrame(next)
        _state.update { it.copy(frameStyle = next) }
    }

    /** 面板皮肤循环：装备栏（战斗/修仙）→ 随身面板（都市/日常）→ 线索面板（悬疑/无限流）。 */
    fun cycleMode() {
        val s = _state.value
        val arc = s.archive
        val cur = when (s.modeStyle) {
            0 -> 0
            1 -> 1
            2 -> 2
            else -> when (arc?.theme?.mode) {
                "combat" -> 0
                "mystery" -> 2
                else -> 1
            }
        }
        val next = (cur + 1) % 3
        saveMode(next)
        _state.update { it.copy(modeStyle = next) }
    }

    fun openChar(name: String) = _state.update {
        it.copy(selectedChar = name, charMode = 0)
    }

    fun closeChar() = _state.update { it.copy(selectedChar = null) }

    fun setCharMode(mode: Int) = _state.update { it.copy(charMode = mode) }

    fun setRelMode(mode: Int) = _state.update { it.copy(relMode = mode) }

    fun setRelCenter(name: String?) = _state.update { it.copy(relCenter = name) }
}
