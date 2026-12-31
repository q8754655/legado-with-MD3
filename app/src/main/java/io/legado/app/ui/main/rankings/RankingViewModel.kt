package io.legado.app.ui.main.rankings

import android.app.Application
import androidx.lifecycle.viewModelScope
import io.legado.app.base.BaseViewModel
import io.legado.app.data.entities.SearchBook
import io.legado.app.data.repository.BookRepository
import io.legado.app.data.repository.BookSourceRepository
import io.legado.app.domain.usecase.AddToBookshelfResult
import io.legado.app.domain.usecase.AddToBookshelfUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RankingState(
    val platform: RankingPlatform = RankingPlatform.QIDIAN,
    val chart: String = "yuepiao",
    val category: String = "",
    val gender: String = "male",
    val categories: List<RankingCategory> = emptyList(),
    val content: RankingUiState? = null,
    val sourceRanks: List<RankSourceRank> = emptyList(),
    val resolving: Boolean = false,
    val resolvingText: String = "",
    val refreshing: Boolean = false,
    val shelfKeys: Set<String> = emptySet(),
    /** 榜单顺序被手动调整后递增，驱动界面重新取 charts() */
    val chartOrderVersion: Int = 0,
    /** 刺猬猫 / 飞卢动态作者榜（聚合榜；飞卢另有静态大神作家榜由界面侧拼接） */
    val authorBoards: List<RankingAuthorBoard> = emptyList(),
    val authorBoardsLoading: Boolean = false,
    val authorBoardsPlatform: RankingPlatform? = null,
    val authorBoardsError: String? = null,
    /** 当前作者主页作品解析结果：书名 -> 带真实封面/书源定位的条目 */
    val authorWorks: Map<String, RankBookItem> = emptyMap(),
    val authorWorksLoading: Boolean = false,
    /** 同名书作者不符被忽略的提示：书名 -> 提示文本 */
    val authorHints: Map<String, String> = emptyMap(),
)

sealed interface RankingEffect {
    data class OpenBookInfo(
        val name: String,
        val author: String,
        val bookUrl: String,
        val origin: String?,
        val cover: String?,
    ) : RankingEffect

    data class OpenReader(val bookUrl: String) : RankingEffect

    data class Message(val text: String) : RankingEffect

    /** 点击榜单条目没有定位到书源：用弹窗明确告知并给出后续操作（去书源管理 / 按书名搜索）。 */
    data class ResolveFailed(val name: String, val noSources: Boolean) : RankingEffect

    data class OpenExploreShow(val title: String?, val sourceUrl: String, val exploreUrl: String?) : RankingEffect
}

class RankingViewModel(
    application: Application,
    private val repository: RankingRepository,
    private val bookSourceRepository: BookSourceRepository,
    private val addToBookshelfUseCase: AddToBookshelfUseCase,
    private val bookRepository: BookRepository,
) : BaseViewModel(application) {

    private val _state = MutableStateFlow(RankingState())
    val state: StateFlow<RankingState> = _state

    private val _effects = MutableSharedFlow<RankingEffect>(extraBufferCapacity = 8)
    val effects = _effects.asSharedFlow()

    private var loadJob: Job? = null

    /** 榜单页本地状态（最近停留的平台/榜型/题材/性别、榜单胶囊顺序）。 */
    private val uiPrefs by lazy {
        application.getSharedPreferences("ranking_ui_v1", android.content.Context.MODE_PRIVATE)
    }

    /** 各榜单列表滚动位置：key = 平台|榜型|题材|性别 -> (firstVisibleItemIndex, offset) */
    private val scrollPositions = HashMap<String, Pair<Int, Int>>()

    fun scrollKey(platform: RankingPlatform, chart: String, category: String, gender: String): String =
        "${platform.name}|$chart|$category|$gender"

    fun saveScrollPosition(key: String, index: Int, offset: Int) {
        if (key.isBlank()) return
        if (index <= 0 && offset <= 0) {
            scrollPositions.remove(key)
            uiPrefs.edit().remove("scroll_$key").apply()
            return
        }
        val old = scrollPositions[key]
        scrollPositions[key] = index to offset
        // 内存记录实时更新；落盘按名次变化或偏移变化 ≥32px 节流，重启后也能回到原位置
        if (old == null || old.first != index || kotlin.math.abs(old.second - offset) >= 32) {
            uiPrefs.edit().putString("scroll_$key", "$index:$offset").apply()
        }
    }

    fun scrollPosition(key: String): Pair<Int, Int>? {
        scrollPositions[key]?.let { return it }
        val raw = uiPrefs.getString("scroll_$key", null) ?: return null
        val parts = raw.split(":")
        if (parts.size != 2) return null
        val index = parts[0].toIntOrNull() ?: return null
        val offset = parts[1].toIntOrNull() ?: return null
        return index to offset
    }

    init {
        restoreSelection()
        loadCategoriesThenLoad(preserveSelection = true)
        viewModelScope.launch {
            _state.update { it.copy(sourceRanks = runCatching { repository.userExploreSources() }.getOrDefault(emptyList())) }
        }
        viewModelScope.launch {
            runCatching {
                bookRepository.getAllBooks().collect { books ->
                    _state.update { it.copy(shelfKeys = books.map { b -> rankShelfKey(b.name) }.toSet()) }
                }
            }
        }
        startPeriodicCheck()
    }

    /** 每 5 分钟检查一次：缓存超过 10 分钟就静默重新拉取，不弹 Loading、不打断当前列表。 */
    private fun startPeriodicCheck() {
        viewModelScope.launch {
            while (isActive) {
                delay(5 * 60 * 1000L)
                if (loadJob?.isActive == true) continue
                val s = _state.value
                val at = runCatching {
                    repository.cachedAt(s.platform, s.chart, s.category, s.gender)
                }.getOrDefault(0L)
                if (at <= 0L || System.currentTimeMillis() - at < RankingRepository.CACHE_TTL_MS) continue
                load(force = true, silent = true)
            }
        }
    }

    /** 榜单页榜单胶囊的本地顺序（每个平台各自保存，长按拖拽调整后立即生效）。 */
    fun charts(platform: RankingPlatform = _state.value.platform): List<RankChartSpec> {
        val base = repository.charts(platform)
        val saved = uiPrefs.getString("chart_order_${platform.name}", null)
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            .orEmpty()
        if (saved.isEmpty()) return base
        val byKey = base.associateBy { it.key }
        val ordered = saved.mapNotNull { byKey[it] }
        return ordered + base.filter { c -> saved.none { it == c.key } }
    }

    fun reorderCharts(platform: RankingPlatform, orderedKeys: List<String>) {
        if (orderedKeys.isEmpty()) return
        uiPrefs.edit().putString("chart_order_${platform.name}", orderedKeys.joinToString(",")).apply()
        _state.update { it.copy(chartOrderVersion = it.chartOrderVersion + 1) }
    }

    /** 恢复上次停留的榜单页（平台 / 榜型 / 题材 / 性别），实现「固定页面」。 */
    private fun restoreSelection() {
        val savedPlatform = uiPrefs.getString("last_platform", null)
            ?.let { runCatching { RankingPlatform.valueOf(it) }.getOrNull() } ?: return
        val savedGender = uiPrefs.getString("last_gender", null)
            ?.takeIf { it == "male" || it == "female" } ?: "male"
        val platformCharts = charts(savedPlatform)
        val savedChart = uiPrefs.getString("last_chart_${savedPlatform.name}", null)
        val chart = platformCharts.firstOrNull { it.key == savedChart }?.key
            ?: platformCharts.firstOrNull()?.key ?: return
        val savedCategory = uiPrefs.getString(
            "last_category_${savedPlatform.name}_${savedGender}_$chart", null
        ).orEmpty()
        _state.update {
            it.copy(platform = savedPlatform, chart = chart, gender = savedGender, category = savedCategory)
        }
    }

    /** 记录当前榜单页选择，下次进入（含重启）回到同一页面。 */
    private fun persistSelection() {
        val s = _state.value
        uiPrefs.edit()
            .putString("last_platform", s.platform.name)
            .putString("last_gender", s.gender)
            .putString("last_chart_${s.platform.name}", s.chart)
            .putString("last_category_${s.platform.name}_${s.gender}_${s.chart}", s.category)
            .apply()
    }

    fun selectPlatform(platform: RankingPlatform) {
        val firstChart = repository.charts(platform).first().key
        authorBoardJob?.cancel()
        _state.update {
            it.copy(
                platform = platform, chart = firstChart, category = "", categories = emptyList(),
                authorBoards = emptyList(), authorBoardsLoading = false,
                authorBoardsPlatform = null, authorBoardsError = null,
            )
        }
        persistSelection()
        loadCategoriesThenLoad()
    }

    private var authorBoardJob: Job? = null

    /**
     * 刺猬猫 / 飞卢作者榜：聚合官方全部作品榜生成热度作家榜。
     * 结果在 Repository 层缓存 3 小时；同一平台重复进入不重复计算。
     */
    fun loadAuthorBoards(platform: RankingPlatform, force: Boolean = false) {
        if (platform != RankingPlatform.CIWEIMIAO && platform != RankingPlatform.FEILU) return
        val cur = _state.value
        if (cur.platform != platform) return
        if (!force) {
            if (cur.authorBoardsLoading && cur.authorBoardsPlatform == platform) return
            if (cur.authorBoardsPlatform == platform && cur.authorBoards.isNotEmpty()) return
        }
        authorBoardJob?.cancel()
        _state.update {
            it.copy(
                authorBoards = if (force) it.authorBoards else emptyList(),
                authorBoardsLoading = true,
                authorBoardsPlatform = platform,
                authorBoardsError = null,
            )
        }
        authorBoardJob = viewModelScope.launch {
            val result = runCatching { repository.aggregatedAuthorBoard(platform) }
            val board = result.getOrNull()
            _state.update { s ->
                if (s.platform != platform) s
                else s.copy(
                    authorBoards = listOfNotNull(board),
                    authorBoardsLoading = false,
                    authorBoardsPlatform = platform,
                    authorBoardsError = if (board == null) {
                        result.exceptionOrNull()?.message ?: "作家榜聚合失败，请稍后重试"
                    } else null,
                )
            }
        }
    }

    fun selectChart(chart: String) {
        if (_state.value.chart == chart) return
        _state.update { it.copy(chart = chart) }
        persistSelection()
        load()
    }

    fun selectCategory(category: String) {
        _state.update { it.copy(category = category) }
        persistSelection()
        load()
    }

    fun setGender(gender: String) {
        if (_state.value.gender == gender) return
        val platform = _state.value.platform
        _state.update { it.copy(gender = gender, category = "", categories = emptyList()) }
        persistSelection()
        loadCategoriesThenLoad()
    }

    fun refresh() {
        _state.update { it.copy(refreshing = true) }
        load(force = true)
    }

    fun refreshSourceRanks() {
        viewModelScope.launch {
            _state.update { it.copy(sourceRanks = runCatching { repository.userExploreSources() }.getOrDefault(emptyList())) }
        }
        viewModelScope.launch {
            runCatching {
                bookRepository.getAllBooks().collect { books ->
                    _state.update { it.copy(shelfKeys = books.map { b -> rankShelfKey(b.name) }.toSet()) }
                }
            }
        }
    }

    private fun loadCategoriesThenLoad(preserveSelection: Boolean = false) {
        viewModelScope.launch {
            val s = _state.value
            val cats = runCatching { repository.categories(s.platform, s.gender) }.getOrDefault(emptyList())
            _state.update {
                if (it.platform == s.platform && it.gender == s.gender) {
                    val keep = it.category.takeIf { c -> preserveSelection && cats.any { cat -> cat.key == c } }
                    val chosen = keep ?: if (preserveSelection) {
                        cats.firstOrNull { cat -> cat.key == "" }?.key ?: cats.firstOrNull()?.key ?: ""
                    } else {
                        cats.firstOrNull()?.key ?: ""
                    }
                    it.copy(categories = cats, category = chosen)
                } else it
            }
            persistSelection()
            load()
        }
    }

    fun load(force: Boolean = false, silent: Boolean = false) {
        val s = _state.value
        loadJob?.cancel()
        if (!force || _state.value.content !is RankingUiState.Content) {
            _state.update {
                it.copy(content = RankingUiState.Loading(s.platform, s.chart), refreshing = if (force) it.refreshing else false)
            }
        }
        loadJob = viewModelScope.launch {
            val result = runCatching {
                repository.fetch(s.platform, s.chart, s.category, s.gender, force)
            }
            result.onSuccess { r ->
                _state.update { cur ->
                    if (cur.platform != s.platform || cur.chart != s.chart ||
                        cur.category != s.category || cur.gender != s.gender
                    ) return@update cur
                    cur.copy(
                        refreshing = false,
                        content = RankingUiState.Content(
                            platform = s.platform,
                            chart = s.chart,
                            category = s.category,
                            items = r.items,
                            updatedAt = r.updatedAt,
                            fromSourceFallback = r.fromSource,
                            stale = r.stale,
                            gender = s.gender,
                        )
                    )
                }
            }.onFailure { e ->
                _state.update { cur ->
                    if (cur.platform != s.platform || cur.chart != s.chart ||
                        cur.category != s.category || cur.gender != s.gender
                    ) return@update cur
                    // 后台定时静默检查失败：保留当前列表，不把正在看的榜单冲成错误页
                    if (silent && cur.content is RankingUiState.Content) {
                        return@update cur.copy(refreshing = false)
                    }
                    cur.copy(
                        refreshing = false,
                        content = RankingUiState.Error(
                            platform = s.platform,
                            chart = s.chart,
                            message = e.message ?: "加载失败",
                        )
                    )
                }
            }
        }
    }

    /** 点击榜单条目：先自动选最优书源，再进入详情页；找不到源则给出明确提示。 */
    fun openItem(item: RankBookItem) {
        if (item.resolvedBookUrl != null && item.resolvedOrigin != null) {
            _effects.tryEmit(
                RankingEffect.OpenBookInfo(
                    name = item.name,
                    author = item.author,
                    bookUrl = item.resolvedBookUrl,
                    origin = item.resolvedOrigin,
                    cover = item.cover,
                )
            )
            return
        }
        resolve(item) { sb ->
            _effects.tryEmit(
                RankingEffect.OpenBookInfo(
                    name = sb.name,
                    author = sb.author,
                    bookUrl = sb.bookUrl,
                    origin = sb.origin,
                    cover = sb.coverUrl ?: item.cover,
                )
            )
        }
    }

    fun addToShelf(item: RankBookItem) {
        resolve(item) { sb ->
            viewModelScope.launch {
                val result = runCatching { addToBookshelfUseCase.execute(sb) }.getOrNull()
                val msg = when (result) {
                    AddToBookshelfResult.Added -> "已加入书架：《${sb.name}》"
                    is AddToBookshelfResult.Conflict -> {
                        val exist = result.conflict.candidates.firstOrNull()?.name
                        if (exist != null) "书架里已有《$exist》，无需重复加入" else "书架里已有同一本书，无需重复加入"
                    }
                    null -> "加入书架失败，请稍后重试"
                }
                _effects.tryEmit(RankingEffect.Message(msg))
            }
        }
    }

    fun readNow(item: RankBookItem) {
        resolve(item) { sb ->
            viewModelScope.launch {
                val result = runCatching { addToBookshelfUseCase.execute(sb) }.getOrNull()
                when (result) {
                    AddToBookshelfResult.Added -> _effects.tryEmit(RankingEffect.OpenReader(sb.bookUrl))
                    is AddToBookshelfResult.Conflict -> {
                        val exist = result.conflict.candidates.firstOrNull()?.bookUrl
                        if (exist != null) {
                            _effects.tryEmit(RankingEffect.OpenReader(exist))
                        } else {
                            _effects.tryEmit(RankingEffect.Message("书架里已有同一本书，请从书架打开"))
                        }
                    }
                    null -> _effects.tryEmit(RankingEffect.Message("打开失败，请稍后重试"))
                }
            }
        }
    }

    /** 作者作品点击：同样走自动选源进入详情页。 */
    fun openWork(workName: String, author: String) {
        val pseudo = RankBookItem(
            id = "author:$workName",
            platform = _state.value.platform,
            name = workName,
            author = author,
        )
        openItem(pseudo)
    }

    private var authorWorksJob: Job? = null
    private var authorWorksKey: String = ""

    /**
     * 作者主页作品：先把作者自带的封面/书源信息（聚合榜 workItems）铺上，
     * 其余作品按平台在线解析真实封面与书源定位（并发 4，结果缓存 7 天），逐条回填。
     */
    fun loadAuthorWorks(author: RankingAuthor, platform: RankingPlatform) {
        val key = "${platform.name}|${author.name}"
        if (authorWorksKey == key) return
        authorWorksJob?.cancel()
        authorWorksKey = key
        val preset = LinkedHashMap<String, RankBookItem>()
        author.workItems.forEach { wi ->
            preset[wi.name] = RankBookItem(
                id = "authorwork:${author.name}:${wi.name}",
                platform = platform,
                name = wi.name,
                author = author.name,
                cover = wi.cover,
                resolvedBookUrl = wi.bookUrl.takeIf { it.isNotBlank() },
                resolvedOrigin = wi.origin.takeIf { it.isNotBlank() },
                resolvedTocUrl = wi.tocUrl.takeIf { it.isNotBlank() },
            )
        }
        val works = LinkedHashSet<String>().apply {
            addAll(author.workItems.map { it.name })
            addAll(author.works)
        }.filter { it.isNotBlank() }
        val pending = works.filter { w ->
            val pre = preset[w]
            // 预置条目：封面或书源定位缺一项就需要在线补齐
            pre == null || pre.cover.isBlank() || pre.resolvedBookUrl.isNullOrBlank() || pre.resolvedOrigin.isNullOrBlank()
        }
        _state.update { it.copy(authorWorks = preset, authorWorksLoading = pending.isNotEmpty(), authorHints = emptyMap()) }
        if (pending.isEmpty()) return
        authorWorksJob = viewModelScope.launch {
            coroutineScope {
                val sem = Semaphore(4)
                pending.forEach { w ->
                    launch(Dispatchers.IO) {
                        val item = sem.withPermit {
                            runCatching { repository.resolveAuthorWork(w, author.name, platform) }.getOrNull()
                        }
                        if (item != null) {
                            _state.update { cur ->
                                if (authorWorksKey != key) cur
                                else cur.copy(authorWorks = cur.authorWorks + (w to item))
                            }
                        }
                    }
                }
            }
            if (authorWorksKey == key) {
                val hints = pending.mapNotNull { w ->
                    repository.authorWorkHint(w, author.name, platform)?.let { w to it }
                }.toMap()
                _state.update { it.copy(authorWorksLoading = false, authorHints = hints) }
            }
        }
    }

    /** 作者主页作品点击：已解析出书源定位就直接进书籍详情；否则回退自动选源。 */
    fun openAuthorWork(workName: String, authorName: String) {
        val item = _state.value.authorWorks[workName]
        if (item != null && !item.resolvedBookUrl.isNullOrBlank() && !item.resolvedOrigin.isNullOrBlank()) {
            if (item.authorMismatch && item.author.trim().isNotEmpty() && item.author.trim() != authorName.trim()) {
                _effects.tryEmit(
                    RankingEffect.Message(
                        "提示：《${item.name.ifBlank { workName }}》作者为「${item.author}」，与「$authorName」写法有出入"
                    )
                )
            }
            _effects.tryEmit(
                RankingEffect.OpenBookInfo(
                    name = item.name.ifBlank { workName },
                    author = item.author.ifBlank { authorName },
                    bookUrl = item.resolvedBookUrl,
                    origin = item.resolvedOrigin,
                    cover = item.cover.takeIf { it.isNotBlank() },
                )
            )
            return
        }
        openWork(workName, authorName)
    }

    private fun resolve(item: RankBookItem, onResolved: (SearchBook) -> Unit) {
        // 榜单条目自带真实书源（刺猬猫直连内置源 / 探索榜书源），无需再全网搜索
        val directUrl = item.resolvedBookUrl
        val directOrigin = item.resolvedOrigin
        if (!directUrl.isNullOrBlank() && !directOrigin.isNullOrBlank()) {
            val source = runCatching { bookSourceRepository.getBookSourceSync(directOrigin) }.getOrNull()
            if (source != null) {
                onResolved(
                    SearchBook(
                        bookUrl = directUrl,
                        origin = directOrigin,
                        originName = source.bookSourceName,
                        name = item.name,
                        author = item.author,
                        kind = item.category.takeIf { it.isNotBlank() },
                        coverUrl = item.cover.takeIf { it.isNotBlank() },
                        intro = item.intro.takeIf { it.isNotBlank() },
                        tocUrl = item.resolvedTocUrl ?: directUrl,
                    )
                )
                return
            }
        }
        if (_state.value.resolving) return
        _state.update { it.copy(resolving = true, resolvingText = "正在书源中定位《${item.name}》…") }
        viewModelScope.launch {
            val found = runCatching {
                repository.resolveBestSource(item.name, item.author, item.platform)
            }.getOrNull()
            _state.update { it.copy(resolving = false, resolvingText = "") }
            if (found != null) {
                onResolved(found)
            } else {
                val noSources = runCatching { bookSourceRepository.getAllEnabled().isEmpty() }.getOrDefault(false)
                _effects.tryEmit(RankingEffect.ResolveFailed(item.name, noSources))
            }
        }
    }
}
