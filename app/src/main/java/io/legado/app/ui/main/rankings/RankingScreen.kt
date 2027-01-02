package io.legado.app.ui.main.rankings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.legado.app.ui.main.explore.ExploreRouteScreen
import io.legado.app.ui.widget.components.AppPullToRefresh
import io.legado.app.ui.widget.components.alert.AppAlertDialog
import io.legado.app.ui.widget.components.reorderAccessibility
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.koin.androidx.compose.koinViewModel

private fun RankingPlatform.accentColor() = Color(accent.toInt())
private fun RankingPlatform.softColor() = Color(accentSoft.toInt())

private fun formatClock(ts: Long): String {
    if (ts <= 0L) return "--:--"
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
}

@Composable
fun RankingRouteScreen(
    onOpenBookInfo: (name: String, author: String, bookUrl: String, origin: String?, coverPath: String?) -> Unit,
    onOpenReadBook: (bookUrl: String) -> Unit,
    onOpenExploreShow: (title: String?, sourceUrl: String, exploreUrl: String?) -> Unit,
    onOpenLogin: (sourceUrl: String) -> Unit,
    onOpenEdit: (sourceUrl: String) -> Unit,
    onOpenSearch: (scope: String) -> Unit,
    onOpenSourceManage: () -> Unit = {},
    onSearchBook: (String) -> Unit = {},
    viewModel: RankingViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingExploreShow by remember { mutableStateOf<Triple<String?, String, String?>?>(null) }
    var resolveFailure by remember { mutableStateOf<RankingEffect.ResolveFailed?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                is RankingEffect.OpenBookInfo -> onOpenBookInfo(
                    effect.name, effect.author, effect.bookUrl, effect.origin, effect.cover
                )
                is RankingEffect.OpenReader -> onOpenReadBook(effect.bookUrl)
                is RankingEffect.Message -> {
                    android.widget.Toast.makeText(context, effect.text, android.widget.Toast.LENGTH_SHORT).show()
                }
                is RankingEffect.ResolveFailed -> resolveFailure = effect
                is RankingEffect.OpenExploreShow -> pendingExploreShow =
                    Triple(effect.title, effect.sourceUrl, effect.exploreUrl)
            }
        }
    }

    // 原本的「发现源」页面完整保留，从榜单右上角进入。
    var showLegacyExplore by remember { mutableStateOf(false) }
    if (showLegacyExplore) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            ExploreRouteScreen(
                onOpenExploreShow = onOpenExploreShow,
                onOpenLogin = onOpenLogin,
                onOpenEdit = onOpenEdit,
                onOpenSearch = onOpenSearch,
            )
            Surface(
                modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(10.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                shadowElevation = 4.dp,
            ) {
                IconButton(onClick = { showLegacyExplore = false }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回榜单")
                }
            }
        }
        return
    }

    pendingExploreShow?.let { (title, sourceUrl, exploreUrl) ->
        LaunchedEffect(title, sourceUrl, exploreUrl) {
            pendingExploreShow = null
            onOpenExploreShow(title, sourceUrl, exploreUrl)
        }
    }

    Box(Modifier.fillMaxSize()) {
    RankingScreen(
        state = state,
        charts = viewModel.charts(),
        dynamicAuthorBoards = state.authorBoards,
        authorBoardsLoading = state.authorBoardsLoading,
        authorBoardsError = state.authorBoardsError,
        onLoadAuthorBoards = viewModel::loadAuthorBoards,
        onSelectPlatform = viewModel::selectPlatform,
        onSelectChart = viewModel::selectChart,
        onReorderCharts = viewModel::reorderCharts,
        onSelectCategory = viewModel::selectCategory,
        onSetGender = viewModel::setGender,
        onRefresh = viewModel::refresh,
        onRefreshSourceRanks = viewModel::refreshSourceRanks,
        onOpenItem = viewModel::openItem,
        onAddToShelf = viewModel::addToShelf,
        onReadNow = viewModel::readNow,
        onOpenWork = viewModel::openAuthorWork,
        authorWorks = state.authorWorks,
        authorWorksLoading = state.authorWorksLoading,
        authorHints = state.authorHints,
        onLoadAuthorWorks = viewModel::loadAuthorWorks,
        scrollPosition = viewModel::scrollPosition,
        onSaveScroll = viewModel::saveScrollPosition,
        onOpenSourceManage = onOpenSourceManage,
        onOpenLegacyExplore = { showLegacyExplore = true },
        onOpenSourceRank = { rank ->
            pendingExploreShow = Triple(rank.exploreTitle, rank.sourceUrl, rank.exploreUrl)
        },
    )
    if (state.resolving) {
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 36.dp),
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.inverseSurface,
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                )
                Text(
                    state.resolvingText.ifBlank { "正在定位书籍…" },
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    fontSize = 12.5.sp,
                )
            }
        }
    }
    }

    resolveFailure?.let { failure ->
        AppAlertDialog(
            show = true,
            onDismissRequest = { resolveFailure = null },
            title = "未能打开《${failure.name}》",
            text = if (failure.noSources) {
                "还没有启用书源，无法定位这本书的阅读来源。可以先导入或启用书源，再回来点击打开详情。"
            } else {
                "可用书源里没有找到这本书，可以检查书源状态，或直接按书名搜索。"
            },
            confirmText = "去书源管理",
            onConfirm = {
                resolveFailure = null
                onOpenSourceManage()
            },
            dismissText = "关闭",
            onDismiss = { resolveFailure = null },
            content = {
                TextButton(onClick = {
                    val query = failure.name
                    resolveFailure = null
                    onSearchBook(query)
                }) {
                    Text("按书名搜索")
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RankingScreen(
    state: RankingState,
    charts: List<RankChartSpec>,
    dynamicAuthorBoards: List<RankingAuthorBoard> = emptyList(),
    authorBoardsLoading: Boolean = false,
    authorBoardsError: String? = null,
    onLoadAuthorBoards: (RankingPlatform) -> Unit = {},
    onSelectPlatform: (RankingPlatform) -> Unit,
    onSelectChart: (String) -> Unit,
    onReorderCharts: (RankingPlatform, List<String>) -> Unit,
    onSelectCategory: (String) -> Unit,
    onSetGender: (String) -> Unit,
    onRefresh: () -> Unit,
    onRefreshSourceRanks: () -> Unit,
    onOpenItem: (RankBookItem) -> Unit,
    onAddToShelf: (RankBookItem) -> Unit,
    onReadNow: (RankBookItem) -> Unit,
    onOpenWork: (String, String) -> Unit,
    authorWorks: Map<String, RankBookItem> = emptyMap(),
    authorWorksLoading: Boolean = false,
    authorHints: Map<String, String> = emptyMap(),
    onLoadAuthorWorks: (RankingAuthor, RankingPlatform) -> Unit = { _, _ -> },
    scrollPosition: (String) -> Pair<Int, Int>? = { null },
    onSaveScroll: (String, Int, Int) -> Unit = { _, _, _ -> },
    onOpenSourceManage: () -> Unit,
    onOpenLegacyExplore: () -> Unit,
    onOpenSourceRank: (RankSourceRank) -> Unit,
) {
    val context = LocalContext.current
    var actionItem by remember { mutableStateOf<RankBookItem?>(null) }
    var showChartsSheet by remember { mutableStateOf(false) }
    // 二级页状态用 rememberSaveable：从书籍详情返回后仍停留在原作者主页，不丢页面
    var profileAuthorName by rememberSaveable { mutableStateOf<String?>(null) }
    var profileBoardKey by rememberSaveable { mutableStateOf<String?>(null) }
    var section by rememberSaveable { mutableStateOf("book") }
    var authorBoardKey by rememberSaveable { mutableStateOf("qidian_platinum") }
    val liveVer by RankingAuthors.liveVersion.collectAsStateWithLifecycle()
    val authorBoards = remember(state.platform, dynamicAuthorBoards, liveVer) {
        val statics = boardsForPlatform(state.platform)
        statics + dynamicAuthorBoards.filter { dyn -> statics.none { it.key == dyn.key } }
    }
    val profileBoard: RankingAuthorBoard? = profileBoardKey?.let { key ->
        authorBoards.firstOrNull { it.key == key } ?: RankingAuthors.findBoard(key)
    }
    val profileAuthor: RankingAuthor? = profileAuthorName?.let { nm ->
        profileBoard?.authors?.firstOrNull { it.name == nm } ?: RankingAuthors.findAuthor(nm)
    }
    LaunchedEffect(authorBoards) {
        if (authorBoards.isNotEmpty() && authorBoards.none { it.key == authorBoardKey }) {
            authorBoardKey = authorBoards.first().key
        }
    }
    // 进入作者榜时加载刺猬猫 / 飞卢的聚合作家榜（其它平台为 no-op）
    LaunchedEffect(section, state.platform) {
        if (section == "author") onLoadAuthorBoards(state.platform)
    }
    // 榜单胶囊顺序：本地镜像用于拖拽，松手后把新顺序交回 ViewModel 持久化。
    // 用显式 MutableState 对象，避免拖拽回调闭包捕获到过期的委托变量。
    val chartDisplayState = remember(state.platform, state.chartOrderVersion) {
        mutableStateOf(charts)
    }
    val chartListState = rememberLazyListState()
    var chartDragged by remember(state.platform) { mutableStateOf(false) }
    val chartHaptic = LocalHapticFeedback.current
    val chartReorderState = rememberReorderableLazyListState(chartListState) { from, to ->
        chartDragged = true
        chartDisplayState.value = chartDisplayState.value.toMutableList().apply {
            if (from.index in indices && to.index in indices) add(to.index, removeAt(from.index))
        }
    }
    LaunchedEffect(state.platform, state.chartOrderVersion) {
        if (!chartReorderState.isAnyItemDragging) chartDisplayState.value = charts
    }
    LaunchedEffect(chartReorderState.isAnyItemDragging) {
        if (!chartReorderState.isAnyItemDragging && chartDragged) {
            chartDragged = false
            onReorderCharts(state.platform, chartDisplayState.value.map { it.key })
        }
    }

    // 二级页：作者主页 > 榜单首页
    profileAuthor?.let { author ->
        BackHandler { profileAuthorName = null; profileBoardKey = null }
        AuthorProfilePage(
            author = author,
            board = profileBoard,
            authorWorks = authorWorks,
            worksLoading = authorWorksLoading,
            hints = authorHints,
            onLoadWorks = { onLoadAuthorWorks(author, state.platform) },
            onBack = { profileAuthorName = null; profileBoardKey = null },
            onOpenWork = onOpenWork,
        )
        return
    }

    // 榜单列表滚动位置保持：当前榜（平台|榜型|题材|性别）记住上次滚到的位置，
    // 点书进详情再返回时回到原处，而不是回到顶部。
    val listContent = state.content as? RankingUiState.Content
    val listKey = listContent?.let { "${it.platform.name}|${it.chart}|${it.category}|${it.gender}" }
    val listState = rememberLazyListState()
    var restoredKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(listKey) {
        if (listKey == null) return@LaunchedEffect
        if (restoredKey != listKey) {
            val pos = scrollPosition(listKey)
            if (pos != null && (pos.first > 0 || pos.second > 0)) {
                listState.scrollToItem(pos.first.coerceAtLeast(0), pos.second.coerceAtLeast(0))
            } else {
                listState.scrollToItem(0, 0)
            }
            restoredKey = listKey
        }
    }
    LaunchedEffect(listState, listKey) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (idx, off) ->
                val k = listKey
                if (k != null && restoredKey == k) onSaveScroll(k, idx, off)
            }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        // 顶部标题栏
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("榜单", fontSize = 23.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onBackground)
                val stamp = (state.content as? RankingUiState.Content)?.updatedAt
                Text(
                    text = if (section == "author") {
                        when (state.platform) {
                            RankingPlatform.QIDIAN -> "阅文荣誉作家 · 白金 / 大神 / 十二天王"
                            RankingPlatform.FANQIE -> "番茄作家荣誉 · 殿堂 / 金番"
                            RankingPlatform.FEILU -> "官方大神档案 · 作品榜聚合热度"
                            RankingPlatform.CIWEIMIAO -> "官方作品榜聚合热度 · 非官方"
                        }
                    } else if (stamp != null) "官方榜日 · 更新于 ${formatClock(stamp)}" else "四家平台官方榜单",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (section == "book") {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新", tint = state.platform.accentColor())
                }
            }
            IconButton(onClick = onOpenLegacyExplore) {
                Icon(Icons.Default.Search, contentDescription = "发现源", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 平台胶囊
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RankingPlatform.entries.forEach { p ->
                val selected = p == state.platform
                Surface(
                    onClick = { onSelectPlatform(p) },
                    shape = RoundedCornerShape(999.dp),
                    color = if (selected) p.accentColor() else MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = p.label,
                        modifier = Modifier.padding(vertical = 8.dp),
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }

        // 作品榜 / 作者榜：两套榜单并列为一等入口
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            shape = RoundedCornerShape(15.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                RankingSectionTab(
                    label = "作品榜",
                    subtitle = "热门 · 月票 · 畅销",
                    icon = Icons.Default.Star,
                    selected = section == "book",
                    platform = state.platform,
                    modifier = Modifier.weight(1f),
                ) { section = "book" }
                RankingSectionTab(
                    label = "作者榜",
                    subtitle = when (state.platform) {
                        RankingPlatform.QIDIAN -> "白金 · 大神 · 十二天王"
                        RankingPlatform.FANQIE -> "殿堂 · 金番"
                        RankingPlatform.FEILU -> "大神作家 · 聚合热度"
                        RankingPlatform.CIWEIMIAO -> "热度聚合作家榜"
                    },
                    icon = Icons.Default.Person,
                    selected = section == "author",
                    platform = state.platform,
                    modifier = Modifier.weight(1f),
                ) {
                    section = "author"
                    if (authorBoards.isNotEmpty() && authorBoards.none { it.key == authorBoardKey }) {
                        authorBoardKey = authorBoards.first().key
                    }
                }
            }
        }

        if (section == "book") {
        // 榜型一行：长按标签可拖动调整顺序（每个平台各自记忆）
        LazyRow(
            state = chartListState,
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(chartDisplayState.value, key = { _, c -> c.key }) { index, c ->
                ReorderableItem(state = chartReorderState, key = c.key) { isDragging ->
                    val selected = c.key == state.chart
                    Surface(
                        onClick = { onSelectChart(c.key) },
                        shape = RoundedCornerShape(9.dp),
                        color = if (selected) state.platform.softColor()
                        else if (isDragging) MaterialTheme.colorScheme.surfaceContainerHigh
                        else Color.Transparent,
                        border = if (selected) androidx.compose.foundation.BorderStroke(
                            1.dp, state.platform.accentColor().copy(alpha = 0.45f)
                        ) else null,
                        shadowElevation = if (isDragging) 6.dp else 0.dp,
                        modifier = Modifier
                            .zIndex(if (isDragging) 1f else 0f)
                            .reorderAccessibility(
                                index = index,
                                itemCount = chartDisplayState.value.size,
                            ) { from, to ->
                                chartDisplayState.value = chartDisplayState.value.toMutableList().apply {
                                    if (from in indices && to in indices) add(to, removeAt(from))
                                }
                            }
                            .longPressDraggableHandle(
                                onDragStarted = {
                                    chartHaptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                },
                                onDragStopped = {
                                    chartHaptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                },
                            )
                    ) {
                        Text(
                            c.title,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            fontSize = 12.5.sp,
                            fontWeight = if (selected || isDragging) FontWeight.Bold else FontWeight.Normal,
                            color = if (selected) state.platform.accentColor() else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item(key = "chart_all_entry") {
                Surface(
                    onClick = { showChartsSheet = true },
                    shape = RoundedCornerShape(9.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Text(
                        "全部 ›",
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 男频 / 女频单独一行（起点、番茄）
        val showGender = state.platform == RankingPlatform.QIDIAN || state.platform == RankingPlatform.FANQIE
        if (showGender) {
            LazyRow(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(listOf("male" to "男频", "female" to "女频")) { (key, label) ->
                    val selected = state.gender == key
                    SmallChip(label, selected, state.platform) { onSetGender(key) }
                }
            }
        }
        // 题材分类下移到男频/女频下面单独一行（四平台都有；番茄「百万/十万在读榜」为全站精选不显示）
        val isAggregateChart = isFanqieReadMilestoneChart(state.platform, state.chart)
        val categoryChips = if (isAggregateChart) emptyList() else state.categories
        if (categoryChips.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(categoryChips, key = { it.key.ifEmpty { "__all__" } }) { cat ->
                    val selected = state.category == cat.key
                    SmallChip(cat.title, selected, state.platform) { onSelectCategory(cat.key) }
                }
            }
        }

        // 内容（支持下拉刷新）
        AppPullToRefresh(
            isRefreshing = state.refreshing,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
        Box(Modifier.fillMaxSize()) {
            when (val content = state.content) {
                null, is RankingUiState.Loading -> Column(
                    Modifier.fillMaxSize().padding(top = 60.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(
                        color = state.platform.accentColor(),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("正在获取官方榜单…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                is RankingUiState.Error -> Column(
                    Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 80.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("榜单暂时没拉到", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        content.message,
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        onClick = onRefresh,
                        shape = RoundedCornerShape(999.dp),
                        color = state.platform.accentColor(),
                    ) {
                        Text(
                            "重试",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                        )
                    }
                }

                is RankingUiState.Content -> {
                    val readBadge = when {
                        state.platform == RankingPlatform.FANQIE && state.chart == "million" -> "破百万"
                        state.platform == RankingPlatform.FANQIE && state.chart == "hundredk" -> "破十万"
                        else -> null
                    }
                    val emptyHint = when {
                        state.platform == RankingPlatform.FANQIE && state.chart == "million" ->
                            "当前频道暂无在读 ≥100 万的作品，可切换男频 / 女频"
                        state.platform == RankingPlatform.FANQIE && state.chart == "hundredk" ->
                            "当前频道暂无在读 ≥10 万的作品，可切换男频 / 女频"
                        else -> null
                    }
                    RankingList(
                        content = content,
                        platform = state.platform,
                        readBadge = readBadge,
                        emptyHint = emptyHint,
                        listState = listState,
                        shelfKeys = state.shelfKeys,
                        onOpenItem = onOpenItem,
                        onLongPress = { actionItem = it },
                    )
                }
            }
        }
        }
        } else {
            AuthorSection(
                platform = state.platform,
                boards = authorBoards,
                selectedKey = authorBoardKey,
                onSelectKey = { authorBoardKey = it },
                onOpenAuthor = { author, board ->
                    profileBoardKey = board?.key
                    profileAuthorName = author.name
                },
                loading = authorBoardsLoading,
                error = authorBoardsError,
                onRetry = { onLoadAuthorBoards(state.platform) },
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        }
    }

    // 长按快捷条
    actionItem?.let { item ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { actionItem = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 26.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RankCover(item, width = 48, height = 64)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOf(item.author, item.category).filter { it.isNotBlank() }.joinToString(" · "),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                        if (item.metricText.isNotBlank()) {
                            Text(item.metricText, fontSize = 11.sp, color = item.platform.accentColor())
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickAction(
                        if (rankShelfKey(item.name) in state.shelfKeys) "已在书架 ✓" else "加入书架",
                        Modifier.weight(1f),
                    ) {
                        actionItem = null
                        onAddToShelf(item)
                    }
                    QuickAction("直接阅读", Modifier.weight(1f), primary = true) {
                        actionItem = null
                        onReadNow(item)
                    }
                    QuickAction("复制名+作者", Modifier.weight(1f)) {
                        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("book", "${item.name} ${item.author}".trim()))
                        actionItem = null
                    }
                    QuickAction("详情", Modifier.weight(1f)) {
                        actionItem = null
                        onOpenItem(item)
                    }
                }
            }
        }
    }

    // 全部榜单弹层
    if (showChartsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showChartsSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 24.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text("${state.platform.label} · 全部榜单", fontWeight = FontWeight.Black, fontSize = 17.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    "官方公开页面 · 每 10 分钟自动刷新 · 长按上方榜签可拖动调整顺序",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                chartDisplayState.value.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { c ->
                            Surface(
                                onClick = { onSelectChart(c.key); showChartsSheet = false },
                                shape = RoundedCornerShape(12.dp),
                                color = if (c.key == state.chart) state.platform.softColor() else MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.weight(1f),
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(
                                        c.title,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (c.key == state.chart) state.platform.accentColor() else MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (c.desc.isNotBlank()) {
                                        Text(c.desc, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("我的书源榜", fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text("启用 ${state.sourceRanks.size} 条发现规则", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(6.dp))
                if (state.sourceRanks.isEmpty()) {
                    Text(
                        "未检测到带「发现」规则的书源。导入书源后，这里会列出可用的书源榜。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Surface(onClick = onOpenSourceManage, shape = RoundedCornerShape(999.dp), color = state.platform.accentColor()) {
                        Text("去书源管理", color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    }
                } else {
                    state.sourceRanks.take(30).forEach { rank ->
                        Surface(
                            onClick = { showChartsSheet = false; onOpenSourceRank(rank) },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(rank.exploreTitle, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(rank.sourceName, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                                Text("源", fontSize = 10.sp, color = state.platform.accentColor(), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallChip(label: String, selected: Boolean, platform: RankingPlatform, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) platform.softColor() else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp),
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) platform.accentColor() else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun QuickAction(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(11.dp),
        color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Text(
            text,
            modifier = Modifier.padding(vertical = 10.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (primary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun RankCover(item: RankBookItem, width: Int, height: Int) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .size(width.dp, height.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        item.platform.accentColor().copy(alpha = 0.85f),
                        item.platform.accentColor().copy(alpha = 0.45f),
                    )
                )
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            item.name.take(1),
            color = Color.White.copy(alpha = 0.92f),
            fontWeight = FontWeight.Black,
            fontSize = (height * 0.42f).sp,
        )
        if (item.cover.isNotBlank()) {
            AsyncImage(
                model = item.cover,
                contentDescription = item.name,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RankingList(
    content: RankingUiState.Content,
    platform: RankingPlatform,
    readBadge: String? = null,
    emptyHint: String? = null,
    listState: LazyListState,
    shelfKeys: Set<String>,
    onOpenItem: (RankBookItem) -> Unit,
    onLongPress: (RankBookItem) -> Unit,
) {
    val items = content.items
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 14.dp, end = 14.dp, top = 8.dp, bottom = 28.dp
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (content.fromSourceFallback) {
            item(key = "src_banner") {
                Banner(
                    text = "官方榜暂时抓取失败，当前显示的是书源发现榜（来自书源 · 非官方数据）",
                    color = Color(0xFFFFF4E5),
                    textColor = Color(0xFF9A5B00),
                )
            }
        }
        if (content.stale) {
            item(key = "stale_banner") {
                Banner(
                    text = "网络异常，当前为 ${formatClock(content.updatedAt)} 缓存，数据可能不是最新 · 下拉或点刷新重试",
                    color = Color(0xFFFDECEC),
                    textColor = Color(0xFF9B1C1C),
                )
            }
        }
        if (items.isEmpty()) {
            item(key = "empty") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 70.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("这个榜单暂时没有数据", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        emptyHint ?: "官方页面可能调整了，换一个榜型或稍后重试",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            // 前三名：NO.1 大卡 + 2/3 并排
            item(key = "top3") {
                val first = items.getOrNull(0)
                val second = items.getOrNull(1)
                val third = items.getOrNull(2)
                Column {
                    if (first != null) {
                        TopOneCard(
                            item = first,
                            readBadge = readBadge,
                            onShelf = rankShelfKey(first.name) in shelfKeys,
                            onClick = { onOpenItem(first) },
                            onLongClick = { onLongPress(first) },
                        )
                    }
                    if (second != null || third != null) {
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(2 to second, 3 to third).forEach { (rank, it) ->
                                if (it != null) {
                                    TopSmallCard(
                                        rank = rank,
                                        item = it,
                                        onShelf = rankShelfKey(it.name) in shelfKeys,
                                        modifier = Modifier.weight(1f),
                                        onClick = { onOpenItem(it) },
                                        onLongClick = { onLongPress(it) },
                                    )
                                } else {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
            items(items.drop(3).mapIndexed { i, it -> (i + 4) to it }, key = { it.second.id + "_" + it.first }) { (rank, item) ->
                RankRow(
                    rank = rank,
                    item = item,
                    readBadge = readBadge,
                    onShelf = rankShelfKey(item.name) in shelfKeys,
                    onClick = { onOpenItem(item) },
                    onLongClick = { onLongPress(item) },
                )
            }
        }

    }
}

private fun boardsForPlatform(platform: RankingPlatform): List<RankingAuthorBoard> = when (platform) {
    RankingPlatform.QIDIAN -> RankingAuthors.qidianBoards()
    RankingPlatform.FANQIE -> RankingAuthors.fanqieBoards()
    RankingPlatform.FEILU -> RankingAuthors.feiluBoards()
    else -> emptyList()
}

private fun shortAuthorBoardTitle(board: RankingAuthorBoard): String = when (board.key) {
    "qidian_platinum" -> "白金榜"
    "qidian_master" -> "大神榜"
    "fanqie_hall" -> "殿堂作家"
    "fanqie_gold" -> "金番作家"
    "feilu_guru" -> "大神作家"
    "feilu_agg" -> "飞卢热度榜"
    "ciweimao_agg" -> "刺猬猫热度榜"
    else -> board.title.removeSuffix("作者榜")
}

@Composable
private fun RankingSectionTab(
    label: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    platform: RankingPlatform,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(11.dp),
        color = if (selected) platform.accentColor() else Color.Transparent,
    ) {
        Row(
            modifier = Modifier.padding(vertical = 7.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = if (selected) Color.White else platform.accentColor(),
            )
            Spacer(Modifier.width(5.dp))
            Column {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Black else FontWeight.Bold,
                    color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = subtitle,
                    fontSize = 8.5.sp,
                    color = if (selected) Color.White.copy(alpha = 0.82f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AuthorSection(
    platform: RankingPlatform,
    boards: List<RankingAuthorBoard>,
    selectedKey: String,
    onSelectKey: (String) -> Unit,
    onOpenAuthor: (RankingAuthor, RankingAuthorBoard?) -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    error: String? = null,
    onRetry: () -> Unit = {},
) {
    if (boards.isEmpty()) {
        if (loading) {
            Column(
                modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 60.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(
                    color = platform.accentColor(),
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "正在聚合${platform.label}官方全部作品榜，生成作家榜…",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "首次统计需抓取${platform.label}各榜单前 100 位，约几十秒；之后 3 小时内直接读缓存。",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            return
        }
        if (error != null) {
            Column(
                modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 60.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("作家榜暂时没拉出来", fontSize = 15.sp, fontWeight = FontWeight.Black)
                Spacer(Modifier.height(6.dp))
                Text(
                    error,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                Surface(
                    onClick = onRetry,
                    shape = RoundedCornerShape(999.dp),
                    color = platform.accentColor(),
                ) {
                    Text(
                        "重新聚合",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                    )
                }
            }
            return
        }
        Column(
            modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF243B55), Color(0xFF5B86C9)))),
                contentAlignment = Alignment.Center,
            ) {
                Text("作", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
            }
            Spacer(Modifier.height(14.dp))
            Text("「${platform.label}」暂未发布官方作者榜", fontSize = 15.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(6.dp))
            Text(
                "可切回「作品榜」看热门作品排名；也可以点右上角搜索进入书源发现，按作者找书。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        return
    }
    val editions = remember { RankingAuthors.annualEditions() }
    val hasAnnual = platform == RankingPlatform.QIDIAN && editions.isNotEmpty()
    val isAnnual = hasAnnual && selectedKey == "annual"
    val board = boards.firstOrNull { it.key == selectedKey } ?: boards.first()
    var year by remember { mutableStateOf(editions.firstOrNull()?.year ?: 2026) }
    val edition = editions.firstOrNull { it.year == year } ?: editions.firstOrNull()
    val authors = if (isAnnual && edition != null) edition.authors else board.authors
    val accent = if (isAnnual) Color(0xFF8E1B12) else Color(board.accent)
    val accentEnd = if (isAnnual) Color(0xFFE8A33A) else Color(board.accentEnd)
    val heroTitle = if (isAnnual && edition != null) edition.title else board.title
    val heroBadge = if (isAnnual) "年度评选 · 十二天王" else board.badgeLabel.ifBlank { board.title }
    val heroDesc = if (isAnnual) {
        "年度 12 位最具成长潜力的网络文学作家，被誉为“白金大神预备队”。收录 ${editions.lastOrNull()?.year ?: 2016}–${editions.firstOrNull()?.year ?: 2026} 共 ${editions.size} 届 ${editions.sumOf { it.authors.size }} 位，上方按届切换；不排名次，点开看人物档案与全部作品。"
    } else board.description
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 14.dp, end = 14.dp, top = 8.dp, bottom = 28.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "author_board_chips") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(boards, key = { it.key }) { b ->
                    AuthorBoardChip(
                        title = shortAuthorBoardTitle(b),
                        count = b.authors.size,
                        selected = !isAnnual && b.key == board.key,
                        accent = Color(b.accent),
                    ) { onSelectKey(b.key) }
                }
                if (hasAnnual) {
                    item(key = "annual_chip") {
                        AuthorBoardChip(
                            title = "十二天王",
                            count = editions.sumOf { it.authors.size },
                            selected = isAnnual,
                            accent = Color(0xFF9B1B30),
                        ) { onSelectKey("annual") }
                    }
                }
            }
        }
        if (isAnnual && editions.size > 1) {
            item(key = "annual_years") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(editions, key = { it.year }) { e ->
                        val sel = e.year == year
                        Surface(
                            onClick = { year = e.year },
                            shape = RoundedCornerShape(999.dp),
                            color = if (sel) Color(0xFFB42318) else MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Text(
                                text = "${e.year} 届",
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 5.dp),
                                fontSize = 11.5.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                color = if (sel) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        item(key = "author_hero_${if (isAnnual) "annual_$year" else board.key}") {
            AuthorSectionHero(
                title = heroTitle,
                badgeLabel = heroBadge,
                description = heroDesc,
                count = authors.size,
                accent = accent,
                accentEnd = accentEnd,
                footer = if (isAnnual) "$year 届 · 不排名次 · 点开看人物档案与代表作"
                else if (board.key == "feilu_guru") "按官方大神点数排序 · 点开看人物档案与全部作品"
                else if (board.key.endsWith("_agg")) "据官方作品榜实时聚合 · 非官方排名 · 点开看上榜作品"
                else "不排名次 · 点开看人物档案与代表作",
            )
        }
        items(
            items = authors.chunked(2),
            key = { row ->
                (if (isAnnual) "annual_$year" else "board_${board.key}") + ":" + row.joinToString("|") { it.name }
            },
        ) { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                row.forEach { author ->
                    AuthorBoardCard(
                        author = author,
                        accent = accent,
                        accentEnd = accentEnd,
                        modifier = Modifier.weight(1f),
                        onClick = { onOpenAuthor(author, if (isAnnual) null else board) },
                    )
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item(key = "author_footer") {
            val liveAt = if (platform == RankingPlatform.QIDIAN && !isAnnual) {
                runCatching { RankingAuthors.liveUpdatedAt() }.getOrDefault(0L)
            } else 0L
            val baseFooter = when {
                isAnnual -> "资料据阅文官方公开信息整理 · 按届收录，不排名次"
                board.footer.isNotBlank() -> board.footer
                else -> "资料据公开信息整理 · 作者榜不排名次，按公布名单收录"
            }
            val liveFooter = when {
                platform != RankingPlatform.QIDIAN || isAnnual -> ""
                liveAt > 0L -> " · 每日 07:30 自动更新（上次 ${
                    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(liveAt))
                }）"
                else -> " · 每日 07:30 App 内自动更新"
            }
            Text(
                text = baseFooter + liveFooter,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
private fun AuthorBoardChip(
    title: String,
    count: Int,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) accent else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (selected) null else androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.22f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(Color.White))
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = title,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.Black else FontWeight.Bold,
                color = if (selected) Color.White else accent,
                maxLines = 1,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = "$count",
                fontSize = 10.5.sp,
                color = if (selected) Color.White.copy(alpha = 0.82f) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AuthorSectionHero(
    title: String,
    badgeLabel: String,
    description: String,
    count: Int,
    accent: Color,
    accentEnd: Color,
    footer: String,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF15110F), accent, accentEnd)))
    ) {
        Text(
            text = title.take(1),
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 12.dp),
            color = Color.White.copy(alpha = 0.10f),
            fontSize = 96.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
        )
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(color = Color.White.copy(alpha = 0.20f), shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = badgeLabel,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Surface(color = Color.White.copy(alpha = 0.14f), shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = "共 $count 位",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(9.dp))
            Text(title, color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Black, lineHeight = 31.sp)
            if (description.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    text = description,
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = footer,
                color = Color.White.copy(alpha = 0.80f),
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun AuthorBoardCard(
    author: RankingAuthor,
    accent: Color,
    accentEnd: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AuthorAvatar(
                    author = author,
                    size = 44.dp,
                    accent = accent,
                    accentEnd = accentEnd,
                    fontSize = 18.sp,
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = author.name,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (author.title.isNotBlank()) {
                        Text(
                            text = author.title,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Surface(shape = RoundedCornerShape(6.dp), color = accent.copy(alpha = 0.10f)) {
                Text(
                    text = author.badge,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(7.dp))
            Text(
                text = if (author.works.isNotEmpty()) "代表作《${author.works.first()}》" else "代表作暂未收录",
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = author.reason.ifBlank { author.bio }.ifBlank { "官方公开资料暂未收录详细介绍" },
                fontSize = 9.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 14.sp,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (author.works.isNotEmpty()) "${author.works.size} 部作品" else "资料持续补充中",
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                Text(
                    text = "人物档案 ›",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
            }
        }
    }
}

/**
 * 作者头像：优先加载真人照片（阅文作家主页头像，Coil 缓存），
 * 加载中 / 失败或暂无照片时回退为首字渐变圆。
 */
@Composable
private fun AuthorAvatar(
    author: RankingAuthor,
    size: Dp,
    accent: Color,
    accentEnd: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    translucent: Boolean = false,
) {
    Box(
        modifier.size(size).clip(CircleShape)
            .background(
                if (translucent) Brush.linearGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.12f)))
                else Brush.linearGradient(listOf(accent, accentEnd))
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(author.name.take(1), color = Color.White, fontSize = fontSize, fontWeight = FontWeight.Black)
        if (author.avatar.isNotBlank()) {
            AsyncImage(
                model = author.avatar,
                contentDescription = author.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize().clip(CircleShape),
            )
        }
    }
}

@Composable
private fun ShelfBadge(onDark: Boolean) {
    val bg = if (onDark) Color.White.copy(alpha = 0.24f) else Color(0xFFE8F3EC)
    val fg = if (onDark) Color.White else Color(0xFF1E7B45)
    Text(
        "已在书架",
        fontSize = 8.5.sp,
        fontWeight = FontWeight.Bold,
        color = fg,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(bg)
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

@Composable
private fun Banner(text: String, color: Color, textColor: Color) {
    Surface(color = color, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text(text, color = textColor, fontSize = 11.5.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopOneCard(
    item: RankBookItem,
    readBadge: String? = null,
    onShelf: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val accent = item.platform.accentColor()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(accent.copy(alpha = 0.92f), accent.copy(alpha = 0.62f))))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(color = Color.White.copy(alpha = 0.22f), shape = RoundedCornerShape(6.dp)) {
                Text("NO.1", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
            }
            Spacer(Modifier.width(6.dp))
            if (readBadge != null) {
                Surface(color = Color(0xFFFFE4B8), shape = RoundedCornerShape(6.dp)) {
                    Text("${readBadge}在读", color = Color(0xFF9A4A00), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
            if (onShelf) {
                Spacer(Modifier.width(6.dp))
                ShelfBadge(onDark = true)
            }
            Spacer(Modifier.weight(1f))
            if (item.extra.isNotBlank()) {
                Text(item.extra, color = Color.White.copy(alpha = 0.85f), fontSize = 10.5.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            RankCover(item, width = 74, height = 100)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.name, color = Color.White, fontWeight = FontWeight.Black, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(item.author, color = Color.White.copy(alpha = 0.86f), fontSize = 11.5.sp, maxLines = 1)
                if (item.category.isNotBlank()) {
                    Text(item.category, color = Color.White.copy(alpha = 0.72f), fontSize = 10.5.sp, maxLines = 1)
                }
                if (item.intro.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(item.intro, color = Color.White.copy(alpha = 0.8f), fontSize = 10.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 15.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (item.metricText.isNotBlank()) {
                Text(item.metricText, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Spacer(Modifier.weight(1f))
            Text("查看详情 ›", color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopSmallCard(
    rank: Int,
    item: RankBookItem,
    onShelf: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Surface(
        modifier = modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "NO.$rank",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Black,
                    color = item.platform.accentColor(),
                )
                Spacer(Modifier.weight(1f))
                if (onShelf) {
                    ShelfBadge(onDark = false)
                    Spacer(Modifier.width(4.dp))
                }
                if (item.metricText.isNotBlank()) {
                    Text(item.metricText, fontSize = 10.sp, color = item.platform.accentColor(), maxLines = 1)
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.Top) {
                RankCover(item, width = 44, height = 60)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.name, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp)
                    Spacer(Modifier.height(2.dp))
                    Text(item.author, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (item.category.isNotBlank()) {
                        Text(item.category, fontSize = 9.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RankRow(
    rank: Int,
    item: RankBookItem,
    readBadge: String? = null,
    onShelf: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(13.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                rank.toString(),
                modifier = Modifier.width(32.dp),
                fontSize = 14.sp,
                fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                lineHeight = 16.sp,
            )
            RankCover(item, width = 42, height = 58)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.name,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (onShelf) {
                        Spacer(Modifier.width(4.dp))
                        ShelfBadge(onDark = false)
                    }
                    if (readBadge != null) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            readBadge,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Black,
                            color = Color(0xFFD94A00),
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(Color(0xFFFFF1E8))
                                .border(1.dp, Color(0xFFFFD0AE), RoundedCornerShape(5.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
                Text(
                    listOf(item.author, item.category).filter { it.isNotBlank() }.joinToString(" · "),
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.intro.isNotBlank()) {
                    Text(
                        item.intro,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.82f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (item.metricText.isNotBlank() || item.extra.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    if (item.metricText.isNotBlank()) {
                        Text(item.metricText, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = item.platform.accentColor(), maxLines = 1)
                    }
                    if (item.extra.isNotBlank() && item.extra != item.metricText) {
                        Text(item.extra, fontSize = 9.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun AuthorEntryCard(
    title: String,
    subtitle: String,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = color.copy(alpha = 0.10f),
        border = androidx.compose.foundation.BorderStroke(1.dp, color.copy(alpha = 0.28f)),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, fontWeight = FontWeight.Black, fontSize = 14.sp, color = color)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 14.sp)
        }
    }
}

// ---------------- 作者榜 / 年度专题 / 作者主页 ----------------

/**
 * 作者榜专题页（起点白金/大神、番茄殿堂/金番共用）：
 * 十二天王同款结构 —— 渐变主视觉卡 + 双列人物卡 + 点开人物档案（含称号、理由、全部作品）。
 */
@Composable
private fun AuthorBoardPage(
    board: RankingAuthorBoard,
    onBack: () -> Unit,
    onAuthorClick: (RankingAuthor) -> Unit,
) {
    val accent = Color(board.accent)
    val accentEnd = Color(board.accentEnd)
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()
    ) {
        OverlayTopBar(title = board.title, subtitle = board.subtitle, onBack = onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Column(
                Modifier
                    .padding(horizontal = 14.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Brush.linearGradient(listOf(accent, accentEnd)))
                    .padding(16.dp)
            ) {
                Text(
                    board.badgeLabel.ifBlank { board.title },
                    color = Color.White.copy(alpha = 0.86f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(board.title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black)
                if (board.description.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        board.description,
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "收录 ${board.authors.size} 位 · 不排名次 · 点开看人物档案与全部作品",
                    color = Color.White.copy(alpha = 0.86f),
                    fontSize = 10.5.sp,
                )
            }
            Spacer(Modifier.height(12.dp))
            board.authors.chunked(2).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    row.forEach { author ->
                        AnnualAuthorCard(author, accent, accentEnd, Modifier.weight(1f)) { onAuthorClick(author) }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun AnnualPage(
    onBack: () -> Unit,
    onAuthorClick: (RankingAuthor) -> Unit,
) {
    val editions = remember { RankingAuthors.annualEditions() }
    var year by remember { mutableStateOf(editions.first().year) }
    val edition = editions.firstOrNull { it.year == year } ?: editions.first()
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()
    ) {
        OverlayTopBar(
            title = "十二天王",
            subtitle = "阅文集团年度网络文学榜样作家 · 2016 年创立",
            onBack = onBack,
        )
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            // 年份胶囊
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                editions.forEach { e ->
                    val selected = e.year == year
                    Surface(
                        onClick = { year = e.year },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) Color(0xFFB42318) else MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Text(
                            "${e.year} 届",
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            // 年度主视觉卡
            Column(
                Modifier
                    .padding(horizontal = 14.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF8E1B12), Color(0xFFC24A1E), Color(0xFFE8A33A))
                        )
                    )
                    .padding(16.dp)
            ) {
                Text("${edition.year} 网络文学榜样作家", color = Color(0xFFFFE9C7), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("十二天王", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
                Spacer(Modifier.height(4.dp))
                Text(
                    "年度 12 位最具成长潜力的网络文学作家，被誉为“白金大神预备队”。不排名次，按公布名单收录。",
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                Text("已收录 ${editions.size} 届 · 本届 ${edition.authors.size} 人", color = Color(0xFFFFE9C7), fontSize = 10.5.sp)
            }
            Spacer(Modifier.height(12.dp))
            // 12 人 2 列卡片
            edition.authors.chunked(2).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    row.forEach { author ->
                        AnnualAuthorCard(author, modifier = Modifier.weight(1f)) { onAuthorClick(author) }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun AnnualAuthorCard(
    author: RankingAuthor,
    accent: Color = Color(0xFF8E1B12),
    accentEnd: Color = Color(0xFFE8A33A),
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(10.dp))
                        .background(Brush.linearGradient(listOf(accent, accentEnd))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(author.name.take(1), color = Color.White, fontWeight = FontWeight.Black, fontSize = 19.sp)
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(author.name, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (author.title.isNotBlank()) {
                        Text(
                            author.title,
                            fontSize = 9.5.sp,
                            color = accent,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (author.works.isNotEmpty()) "代表作《${author.works.first()}》" else "代表作暂未收录",
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                author.reason.ifBlank { author.bio },
                fontSize = 9.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 13.5.sp,
            )
        }
    }
}

@Composable
private fun AuthorProfilePage(
    author: RankingAuthor,
    board: RankingAuthorBoard? = null,
    authorWorks: Map<String, RankBookItem> = emptyMap(),
    worksLoading: Boolean = false,
    hints: Map<String, String> = emptyMap(),
    onLoadWorks: () -> Unit = {},
    onBack: () -> Unit,
    onOpenWork: (String, String) -> Unit,
) {
    LaunchedEffect(author.name) { onLoadWorks() }
    val edition = remember(author.year, author.badge) {
        author.year?.takeIf { author.badge.contains("十二天王") }
            ?.let { y -> RankingAuthors.annualEditions().firstOrNull { it.year == y } }
    }
    val accent = board?.let { Color(it.accent) } ?: Color(0xFF7A2E1B)
    val accentEnd = board?.let { Color(it.accentEnd) } ?: Color(0xFFC2954A)
    val isAnnual = author.badge.contains("十二天王")
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()
    ) {
        OverlayTopBar(title = "作者主页", subtitle = author.badge, onBack = onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
            // 头图
            Column(
                Modifier
                    .padding(horizontal = 14.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF2B1B16), accent, accentEnd)
                        )
                    )
                    .padding(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AuthorAvatar(
                        author = author,
                        size = 62.dp,
                        accent = accent,
                        accentEnd = accentEnd,
                        fontSize = 28.sp,
                        translucent = true,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(author.name, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Black)
                        Spacer(Modifier.height(2.dp))
                        Text(author.title.ifBlank { author.badge }, color = Color(0xFFFFE9C7), fontSize = 11.sp)
                        Spacer(Modifier.height(4.dp))
                        Surface(color = Color.White.copy(alpha = 0.18f), shape = RoundedCornerShape(6.dp)) {
                            Text(
                                author.badge,
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                if (author.bio.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(author.bio, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp, lineHeight = 18.sp)
                }
            }

            // 数据条
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 12.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatCell("作品", "${author.works.size} 部", Modifier.weight(1f))
                StatCell("荣誉", author.badge, Modifier.weight(1f))
                if (author.year != null) StatCell("入选年份", "${author.year}", Modifier.weight(1f))
            }

            if (author.reason.isNotBlank() && (author.year != null || !isAnnual)) {
                val reasonTitle = when {
                    isAnnual && author.year != null -> "${author.year} 届十二天王 · 入榜理由"
                    author.year != null -> "${author.year} 年晋级 · 人物档案"
                    else -> "人物档案 · 代表作与评价"
                }
                Column(
                    Modifier.padding(horizontal = 14.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFFDF3E6))
                        .padding(12.dp)
                ) {
                    Text(reasonTitle, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF9A4A00))
                    Spacer(Modifier.height(4.dp))
                    Text(author.reason, fontSize = 11.5.sp, color = Color(0xFF6B4A1F), lineHeight = 17.sp)
                }
            }

            if (author.works.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    "全部作品 / 代表作",
                    modifier = Modifier.padding(horizontal = 14.dp),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Black,
                )
                Spacer(Modifier.height(6.dp))
                author.works.chunked(2).forEach { row ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { work ->
                            val preset = author.workItems.firstOrNull { it.name == work }
                            val resolved = authorWorks[work]
                            val cover = resolved?.cover?.takeIf { it.isNotBlank() }
                                ?: preset?.cover.orEmpty()
                            val ready = !resolved?.resolvedBookUrl.isNullOrBlank() || !preset?.bookUrl.isNullOrBlank()
                            val mismatch = resolved?.authorMismatch == true && resolved.author.trim().isNotBlank()
                            val hint = if (resolved == null) hints[work] else null
                            Surface(
                                onClick = { onOpenWork(work, author.name) },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.weight(1f),
                            ) {
                                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier.width(42.dp).height(58.dp).clip(RoundedCornerShape(6.dp))
                                            .background(Brush.verticalGradient(listOf(accent, accentEnd))),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(work.take(1), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Black)
                                        if (cover.isNotBlank()) {
                                            AsyncImage(
                                                model = cover,
                                                contentDescription = work,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(work, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            when {
                                                mismatch -> "作者名有出入：${resolved!!.author}"
                                                hint != null -> hint
                                                ready -> "${author.name} · 点按进入详情"
                                                else -> "${author.name} · 正在定位封面…"
                                            },
                                            fontSize = 9.5.sp,
                                            color = if (mismatch || hint != null) Color(0xFFB45309)
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = if (hint != null) 2 else 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                Text(
                    text = if (worksLoading) "正在补全作品封面与书源…" else "点击作品直接进入书籍详情（封面按平台实时解析）。",
                    modifier = Modifier.padding(horizontal = 14.dp),
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val siblings = edition?.authors ?: board?.authors
            val siblingsTitle = when {
                edition != null -> "${edition.year} 届同榜作家"
                board != null -> "${board.title}同榜作家"
                else -> ""
            }
            if (siblings != null && siblings.size > 1 && siblingsTitle.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    siblingsTitle,
                    modifier = Modifier.padding(horizontal = 14.dp),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                LazyRow(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(siblings.filter { it.name != author.name }, key = { it.name }) { other ->
                        Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Text(other.name, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, fontSize = 9.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AuthorCard(
    author: RankingAuthor,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(15.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(46.dp).clip(CircleShape)
                        .background(Brush.linearGradient(listOf(Color(0xFF8E1B12), Color(0xFFD9A24A)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(author.name.take(1), color = Color.White, fontWeight = FontWeight.Black, fontSize = 20.sp)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(author.name, fontWeight = FontWeight.Black, fontSize = 15.sp)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            author.badge,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFB42318),
                            modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(Color(0xFFFFF1EF)).padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    if (author.title.isNotBlank()) {
                        Text(author.title, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Text("全部作品 ›", fontSize = 10.5.sp, color = Color(0xFFB42318), fontWeight = FontWeight.Bold)
            }
            if (author.bio.isNotBlank()) {
                Spacer(Modifier.height(7.dp))
                Text(author.bio, fontSize = 11.5.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.82f), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (author.works.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    author.works.take(3).forEach { w ->
                        Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Text(w, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), maxLines = 1)
                        }
                    }
                    if (author.works.size > 3) {
                        Text("共 ${author.works.size} 部", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayTopBar(title: String, subtitle: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = MaterialTheme.colorScheme.onSurface)
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Black)
            if (subtitle.isNotBlank()) {
                Text(subtitle, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
