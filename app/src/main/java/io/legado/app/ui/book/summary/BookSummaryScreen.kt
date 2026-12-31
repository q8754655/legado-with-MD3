package io.legado.app.ui.book.summary

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.domain.model.BookTimeline
import io.legado.app.domain.model.BookTimelineEra
import io.legado.app.domain.model.BookTimelineEvent
import io.legado.app.domain.model.BookTimelinePerson
import io.legado.app.ui.widget.components.AppScaffold
import io.legado.app.ui.widget.components.alert.AppAlertDialog
import io.legado.app.ui.widget.components.progressIndicator.AppCircularProgressIndicator
import io.legado.app.ui.widget.components.progressIndicator.AppLinearProgressIndicator
import io.legado.app.ui.widget.components.topbar.GlassMediumFlexibleTopAppBar
import io.legado.app.ui.widget.components.topbar.GlassTopAppBarDefaults
import io.legado.app.ui.widget.components.topbar.TopBarActionButton
import io.legado.app.ui.widget.components.topbar.TopBarNavigationButton

/**
 * 全本总结（整体时间线）页面 —— 方案 C：年代刻度轴 + 人物线索。
 *
 * 顶部概览（书名 · 年代刻度 · 时间跨度）→ 模式切换「按时间 / 按人物」：
 *  - 按时间：横向年代刻度条（点选年代）+ 该年代的事件卡（可点跳转原章节）
 *  - 按人物：人物 chips + 该人物的全部事件（按时间线顺序）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookSummaryScreen(
    state: BookSummaryUiState,
    onBack: () -> Unit,
    onRegenerate: () -> Unit,
    onRetry: () -> Unit,
    onJumpToChapter: (Int) -> Unit,
) {
    val scrollBehavior = GlassTopAppBarDefaults.defaultScrollBehavior()
    var showRegenerateConfirm by rememberSaveable { mutableStateOf(false) }

    AppScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            GlassMediumFlexibleTopAppBar(
                title = "全本总结",
                subtitle = state.bookName.takeIf { it.isNotBlank() }?.let { "《$it》" },
                scrollBehavior = scrollBehavior,
                navigationIcon = { TopBarNavigationButton(onClick = onBack) },
                actions = {
                    if (state.timeline != null && !state.generating) {
                        TopBarActionButton(
                            onClick = { showRegenerateConfirm = true },
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "重新生成",
                        )
                    }
                },
            )
        },
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.surface),
        ) {
            val timeline = state.timeline
            when {
                state.generating -> GeneratingView(state)
                timeline != null -> TimelineContent(state, timeline, onJumpToChapter)
                state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AppCircularProgressIndicator()
                }
                else -> ErrorView(state, onRetry)
            }
        }
    }

    if (showRegenerateConfirm) {
        AppAlertDialog(
            show = true,
            onDismissRequest = { showRegenerateConfirm = false },
            title = "重新生成全本总结",
            text = "将忽略已有结果，重新调用 AI 从头分析整本书，耗时较长（长篇可能十几分钟）。确定重新生成吗？",
            confirmText = "重新生成",
            onConfirm = {
                showRegenerateConfirm = false
                onRegenerate()
            },
            dismissText = "取消",
            onDismiss = { showRegenerateConfirm = false },
        )
    }
}

// ---------------------------------------------------------------------------
// 生成中 / 失败
// ---------------------------------------------------------------------------

@Composable
private fun GeneratingView(state: BookSummaryUiState) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "正在生成全本总结",
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = scheme.onSurface,
        )
        if (state.bookName.isNotBlank() || state.chapterCount > 0) {
            Spacer(Modifier.height(6.dp))
            val meta = buildString {
                if (state.bookName.isNotBlank()) append("《${state.bookName}》")
                if (state.chapterCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("共 ${state.chapterCount} 章")
                }
            }
            Text(text = meta, fontSize = 13.sp, color = scheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(22.dp))
        val progress = if (state.progressTotal > 0) {
            (state.progressDone.toFloat() / state.progressTotal).coerceIn(0f, 1f)
        } else {
            null
        }
        AppLinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        val label = buildString {
            append(state.progress.ifBlank { "准备中…" })
            if (state.progressTotal > 0) append("（${state.progressDone}/${state.progressTotal}）")
        }
        Text(text = label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = scheme.primary)
        Spacer(Modifier.height(18.dp))
        Text(
            text = "长篇书籍需要多次 AI 分析：先逐段抽取事件，再按故事时间重排成整体时间线，耗时可能数分钟到十几分钟。\n中途退出后重新进入，会从已分析好的段落继续。",
            fontSize = 12.sp,
            color = scheme.onSurfaceVariant,
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun ErrorView(state: BookSummaryUiState, onRetry: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = state.error ?: "生成失败",
            fontSize = 15.sp,
            color = scheme.onSurface,
            lineHeight = 22.sp,
        )
        if (state.isLocal && state.chapterCount > 0) {
            Spacer(Modifier.height(18.dp))
            Surface(
                onClick = onRetry,
                shape = RoundedCornerShape(14.dp),
                color = scheme.primary,
                contentColor = scheme.onPrimary,
            ) {
                Text(
                    text = "重试",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 10.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 内容：概览 + 模式切换 + 时间线 / 人物
// ---------------------------------------------------------------------------

@Composable
private fun TimelineContent(
    state: BookSummaryUiState,
    timeline: BookTimeline,
    onJumpToChapter: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val people = remember(timeline) { timeline.people }
    var mode by rememberSaveable(timeline.events.size, timeline.span) { mutableStateOf(0) }
    var selectedEra by rememberSaveable(timeline.events.size, timeline.span) { mutableStateOf(0) }
    var selectedPerson by rememberSaveable(timeline.events.size, timeline.span) { mutableStateOf("") }

    LaunchedEffect(people) {
        if (people.isNotEmpty() && people.none { it.name == selectedPerson }) {
            selectedPerson = people.first().name
        }
    }
    val eraIndex = selectedEra.coerceIn(0, (timeline.eras.size - 1).coerceAtLeast(0))

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "overview") { OverviewCard(state, timeline) }
        item(key = "mode") { ModeSwitch(mode = mode, onSelect = { mode = it }) }

        if (mode == 0) {
            if (timeline.eras.size > 1) {
                item(key = "rail") {
                    EraRail(eras = timeline.eras, selected = eraIndex, onSelect = { selectedEra = it })
                }
            }
            val era = timeline.eras.getOrNull(eraIndex)
            if (era != null) {
                item(key = "era_title") {
                    val label = buildString {
                        append(era.name)
                        if (era.scene.isNotBlank()) append(" · ").append(era.scene)
                    }
                    SectionTitle(label)
                }
            }
            val events = timeline.eventsOfEra(eraIndex)
            if (events.isEmpty()) {
                item(key = "era_empty") {
                    Text(
                        text = "这个年代暂无事件",
                        fontSize = 13.sp,
                        color = scheme.onSurfaceVariant,
                    )
                }
            } else {
                items(items = events) { ev ->
                    EventCard(
                        event = ev,
                        timeLabel = ev.time,
                        onJump = { onJumpToChapter((ev.fromChapter - 1).coerceAtLeast(0)) },
                    )
                }
            }
        } else {
            item(key = "people") {
                if (people.isEmpty()) {
                    Text(
                        text = "事件里没有提到具体人物",
                        fontSize = 13.sp,
                        color = scheme.onSurfaceVariant,
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        people.forEach { person ->
                            PersonChip(
                                name = person.name,
                                count = person.count,
                                selected = person.name == selectedPerson,
                                onClick = { selectedPerson = person.name },
                            )
                        }
                    }
                }
            }
            val person = selectedPerson.ifBlank { people.firstOrNull()?.name.orEmpty() }
            val personEvents = remember(timeline, person) { timeline.eventsOfPerson(person) }
            if (person.isNotBlank()) {
                item(key = "person_title") { SectionTitle("$person · ${personEvents.size} 事件") }
                items(items = personEvents) { ev ->
                    val eraLabel = timeline.eras
                        .getOrNull(ev.era.coerceIn(0, (timeline.eras.size - 1).coerceAtLeast(0)))
                        ?.name.orEmpty()
                    EventCard(
                        event = ev,
                        timeLabel = ev.time.ifBlank { eraLabel },
                        onJump = { onJumpToChapter((ev.fromChapter - 1).coerceAtLeast(0)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun OverviewCard(state: BookSummaryUiState, timeline: BookTimeline) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = scheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "《${state.bookName.ifBlank { "这本书" }}》· 年代刻度",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
            )
            if (timeline.span.isNotBlank()) {
                Text(
                    text = timeline.span,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = scheme.primary,
                )
            }
            val stat = buildString {
                append("${timeline.eras.size} 个年代 · ${timeline.events.size} 个事件 · ${timeline.people.size} 位人物")
                if (state.chapterCount > 0) append(" · 共 ${state.chapterCount} 章")
            }
            Text(text = stat, fontSize = 12.sp, color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
    )
}

@Composable
private fun ModeSwitch(mode: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ModeChip("按时间", selected = mode == 0) { onSelect(0) }
        ModeChip("按人物", selected = mode == 1) { onSelect(1) }
    }
}

@Composable
private fun ModeChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) scheme.primaryContainer else scheme.surfaceContainerLow,
        contentColor = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
        )
    }
}

/** 方案 C 的横向年代刻度条：每个年代一个刻度点 + 标签，点选切换年代。 */
@Composable
private fun EraRail(
    eras: List<BookTimelineEra>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        eras.forEachIndexed { index, era ->
            val active = index == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelect(index) }
                    .padding(horizontal = 4.dp),
            ) {
                Box(modifier = Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(if (active) 14.dp else 8.dp)
                            .clip(CircleShape)
                            .background(if (active) scheme.primary else scheme.outlineVariant),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = era.name,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    color = if (active) scheme.primary else scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (index < eras.lastIndex) {
                Box(
                    modifier = Modifier
                        .padding(top = 7.dp)
                        .width(20.dp)
                        .height(2.dp)
                        .background(scheme.outlineVariant),
                )
            }
        }
    }
}

@Composable
private fun PersonChip(name: String, count: Int, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) scheme.primary else scheme.surfaceContainerLow,
        contentColor = if (selected) scheme.onPrimary else scheme.onSurface,
    ) {
        Text(
            text = "$name · $count",
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun EventCard(
    event: BookTimelineEvent,
    timeLabel: String,
    onJump: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onJump,
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = event.title,
                    modifier = Modifier.weight(1f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (event.backfill) {
                    Spacer(Modifier.width(8.dp))
                    BackfillBadge()
                }
            }
            val meta = buildList {
                if (timeLabel.isNotBlank()) add(timeLabel)
                if (event.people.isNotEmpty()) add(event.people.joinToString(" · "))
            }.joinToString("  ·  ")
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    fontSize = 11.5.sp,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (event.summary.isNotBlank()) {
                Text(
                    text = event.summary,
                    fontSize = 14.sp,
                    color = scheme.onSurface,
                    lineHeight = 21.sp,
                )
            }
            if (event.impact.isNotBlank()) {
                Text(
                    text = "影响：${event.impact}",
                    fontSize = 12.sp,
                    color = scheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = sourceLabel(event),
                    modifier = Modifier.weight(1f),
                    fontSize = 11.5.sp,
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    text = "跳转 ›",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.primary,
                )
            }
        }
    }
}

@Composable
private fun BackfillBadge() {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = scheme.tertiaryContainer,
    ) {
        Text(
            text = "↩ 回溯",
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = scheme.onTertiaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

private fun sourceLabel(event: BookTimelineEvent): String {
    val from = event.fromChapter.coerceAtLeast(1)
    val to = event.toChapter.coerceAtLeast(from)
    val range = if (from == to) "第 $from 章" else "第 $from–$to 章"
    return if (event.backfill) {
        val reveal = event.revealChapter ?: from
        "↩ 回溯 · 正文第 $reveal 章揭示 · 见于$range"
    } else {
        "来源：$range"
    }
}
