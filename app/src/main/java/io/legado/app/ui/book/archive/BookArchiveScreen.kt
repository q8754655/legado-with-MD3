package io.legado.app.ui.book.archive

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.domain.model.ArchiveCharacter
import io.legado.app.domain.model.ArchiveEvent
import io.legado.app.domain.model.ArchiveRelation
import io.legado.app.domain.model.ArchiveStage
import io.legado.app.domain.model.BookArchive
import io.legado.app.domain.model.CodexEntry
import io.legado.app.domain.model.ItemState
import io.legado.app.domain.model.StageState
import io.legado.app.domain.model.TechState
import io.legado.app.ui.widget.components.AppScaffold
import io.legado.app.ui.widget.components.alert.AppAlertDialog
import io.legado.app.ui.widget.components.progressIndicator.AppCircularProgressIndicator
import io.legado.app.ui.widget.components.topbar.GlassMediumFlexibleTopAppBar
import io.legado.app.ui.widget.components.topbar.GlassTopAppBarDefaults
import io.legado.app.ui.widget.components.topbar.TopBarActionButton
import io.legado.app.ui.widget.components.topbar.TopBarNavigationButton
import io.legado.app.ui.widget.components.topbar.TopBarTextActionButton
import io.legado.app.utils.sendToClip
import io.legado.app.utils.share
import io.legado.app.utils.toastOnUi
import java.io.File
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlin.math.cos
import kotlin.math.sin

/** 页面上的回调集合（避免层层传十几个 lambda）。 */
internal class ArchiveActions(
    val selectTab: (Int) -> Unit,
    val selectStage: (Int) -> Unit,
    val cycleFrame: () -> Unit,
    val cycleMode: () -> Unit,
    val openChar: (String) -> Unit,
    val closeChar: () -> Unit,
    val setCharMode: (Int) -> Unit,
    val setRelMode: (Int) -> Unit,
    val setRelCenter: (String?) -> Unit,
    val jump: (Int) -> Unit,
    val refreshAll: () -> Unit,
    val requestRegenerate: () -> Unit,
    /** 重试失败/缺失的块（只补没有缓存的） */
    val retryFailed: () -> Unit,
    /** 重分析当前阶段（只强制重抽该阶段覆盖的块） */
    val regenerateStage: () -> Unit,
    /** 打开全书物品总览 */
    val openItems: () -> Unit,
    /** 打开 T2 玻璃小窗（owner = 颜色来源角色卡，null 用主题色）。 */
    val openCard: (GlassCard, ArchiveCharacter?) -> Unit,
    /** 按物品名取全书合并后的变动沿革（人物卡/装备栏点物品弹窗也带沿革）。 */
    val itemHistory: (String) -> List<ItemVersion>,
    /** 设定集「补全到最新 / 重试」 */
    val refreshCodex: () -> Unit,
    /** 打开设定集词条详情 */
    val openCodexEntry: (CodexEntry) -> Unit,
    val art: ArchiveArtState,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookArchiveScreen(
    state: BookArchiveUiState,
    onBack: () -> Unit,
    onRefreshAll: () -> Unit,
    onRegenerate: () -> Unit,
    onRegenerateStage: () -> Unit,
    onRetry: () -> Unit,
    onRefreshCodex: () -> Unit,
    onSelectTab: (Int) -> Unit,
    onSelectStage: (Int) -> Unit,
    onCycleFrame: () -> Unit,
    onCycleMode: () -> Unit,
    onOpenChar: (String) -> Unit,
    onCloseChar: () -> Unit,
    onSetCharMode: (Int) -> Unit,
    onSetRelMode: (Int) -> Unit,
    onSetRelCenter: (String?) -> Unit,
    onJumpToChapter: (Int) -> Unit,
) {
    val scrollBehavior = GlassTopAppBarDefaults.defaultScrollBehavior()
    val ctx = LocalContext.current
    var showRegenerateConfirm by rememberSaveable { mutableStateOf(false) }
    val art = rememberArchiveArt()
    var popupCard by remember { mutableStateOf<GlassCard?>(null) }
    var popupOwner by remember { mutableStateOf<ArchiveCharacter?>(null) }
    var showItems by remember { mutableStateOf(false) }
    var codexEntry by remember { mutableStateOf<CodexEntry?>(null) }
    // 词条详情弹层开着时，返回键先收起弹层，不直接退出档案页
    BackHandler(enabled = codexEntry != null) { codexEntry = null }
    // 全书物品合并索引：人物卡/装备栏点物品时按名取沿革，弹窗与「全书物品」总览同源
    val itemHistoryMap = remember(state.archive) {
        state.archive?.let { collectArchiveItems(it).associateBy { e -> e.item.name } }.orEmpty()
    }
    val actions = ArchiveActions(
        selectTab = onSelectTab,
        selectStage = onSelectStage,
        cycleFrame = onCycleFrame,
        cycleMode = onCycleMode,
        openChar = onOpenChar,
        closeChar = onCloseChar,
        setCharMode = onSetCharMode,
        setRelMode = onSetRelMode,
        setRelCenter = onSetRelCenter,
        jump = onJumpToChapter,
        refreshAll = onRefreshAll,
        requestRegenerate = { showRegenerateConfirm = true },
        retryFailed = onRetry,
        regenerateStage = onRegenerateStage,
        openItems = { showItems = true },
        openCard = { card, owner ->
            popupCard = card
            popupOwner = owner
        },
        itemHistory = { name -> itemHistoryMap[name.trim()]?.history.orEmpty() },
        refreshCodex = onRefreshCodex,
        openCodexEntry = { codexEntry = it },
        art = art,
    )

    Box(Modifier.fillMaxSize()) {
        AppScaffold(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            topBar = {
                GlassMediumFlexibleTopAppBar(
                    title = "伴读档案",
                    subtitle = state.bookName.takeIf { it.isNotBlank() }?.let { "《$it》" },
                    scrollBehavior = scrollBehavior,
                    navigationIcon = { TopBarNavigationButton(onClick = onBack) },
                    actions = {
                        if (state.archive != null && !state.generating) {
                            TopBarTextActionButton(
                                onClick = {
                                    state.archive?.let { arc ->
                                        runCatching {
                                            val base = "《${safeExportFileName(state.bookName)}》伴读档案"
                                            val pages = ArchiveExportImage.renderPages(arc, state.bookName, state.author, state.codex)
                                            var savedCount = 0
                                            pages.forEachIndexed { i, bmp ->
                                                val name = if (pages.size == 1) "$base.jpg" else "${base}_${i + 1}.jpg"
                                                val ok = runCatching {
                                                    saveArchiveImageToDownloads(ctx, name, bmp)
                                                }.getOrDefault(false)
                                                bmp.recycle()
                                                if (ok) savedCount++
                                            }
                                            if (savedCount == pages.size) {
                                                if (pages.size == 1) ctx.toastOnUi("长图已保存到 Download/阅读MD3导出")
                                                else ctx.toastOnUi("长图共 ${pages.size} 页已保存到 Download/阅读MD3导出")
                                            } else {
                                                ctx.toastOnUi("长图导出失败（需 Android 10+）")
                                            }
                                        }.onFailure { e ->
                                            ctx.toastOnUi("导图失败：${e.localizedMessage ?: "未知错误"}")
                                        }
                                    }
                                },
                                text = "导图",
                                contentDescription = "导出长图",
                            )
                            TopBarTextActionButton(
                                onClick = {
                                    state.archive?.let { arc ->
                                        runCatching {
                                            val md = ArchiveExport.toMarkdown(arc, state.bookName, state.author, state.codex)
                                            val name = "《${safeExportFileName(state.bookName)}》伴读档案.md"
                                            val dir = File(ctx.cacheDir, "archive_export").apply { mkdirs() }
                                            val file = File(dir, name).apply { writeText(md, Charsets.UTF_8) }
                                            // 总是先把 Markdown 复制到剪贴板（没有可接收分享的 App 时也能直接用）
                                            runCatching { ctx.sendToClip(md) }
                                            val saved = runCatching { saveArchiveExportToDownloads(ctx, name, md) }.getOrDefault(false)
                                            if (saved && !hasTextShareTarget(ctx)) {
                                                ctx.toastOnUi("已保存到 Download/阅读MD3导出，并复制到剪贴板")
                                            }
                                            if (hasTextShareTarget(ctx)) {
                                                ctx.share(file, "text/plain", "分享伴读档案")
                                            }
                                        }.onFailure { e ->
                                            ctx.toastOnUi("导出失败：${e.localizedMessage ?: "未知错误"}")
                                        }
                                    }
                                },
                                text = "导出",
                                contentDescription = "导出 Markdown",
                            )
                            TopBarActionButton(
                                onClick = onRefreshAll,
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "补全到最新",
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
                val archive = state.archive
                when {
                    state.generating && archive == null -> GeneratingView(state)
                    archive != null -> ArchiveContent(state, archive, actions)
                    state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        AppCircularProgressIndicator()
                    }
                    else -> ErrorView(state.error ?: "加载失败", onRetry)
                }
            }
        }
        val sel = state.selectedChar
        val archive = state.archive
        if (sel != null && archive != null) {
            CharProfileOverlay(archive, sel, state, effectiveFrame(state, archive), actions)
        }
        // 全书物品总览（物品柜）：先于 T2 玻璃小窗渲染，点条目再叠一层物品弹窗
        if (showItems && archive != null) {
            val itemsTone = remember(archive.theme.hue) { ArchiveTone.of(archive.theme.hue) }
            ArchiveItemsOverlay(
                archive = archive,
                tone = itemsTone,
                art = art,
                onPick = { item, owner, history ->
                    popupCard = itemCard(item, owner, history)
                    popupOwner = owner
                },
                onClose = { showItems = false },
            )
        }
        // 设定集词条详情（藏经阁 / 异能阁 / 灵兽谱 …）
        val selCodex = codexEntry
        if (selCodex != null && archive != null) {
            CodexEntryOverlay(
                entry = selCodex,
                codex = state.codex,
                tone = ArchiveTone.of(archive.theme.hue),
                onClose = { codexEntry = null },
                onJumpChapter = { idx ->
                    codexEntry = null
                    onJumpToChapter(idx)
                },
                onOpenEntry = { e -> codexEntry = e },
                onOpenPerson = { who ->
                    codexEntry = null
                    onOpenChar(who)
                    onSelectTab(1)
                },
            )
        }
        // T2 玻璃小窗（物品 / 功法本事 / 境界地位 / 事件 / 关系），颜色跟角色卡走
        val card = popupCard
        val themeHue = archive?.theme?.hue ?: 0
        val themeAccent = remember(themeHue) { ArchiveTone.of(themeHue).strong }
        if (card != null) {
            val accent = popupOwner?.let { charColor(it) } ?: themeAccent
            GlassCardOverlay(
                card = card,
                accent = accent,
                art = art,
                onClose = { popupCard = null },
                onJump = { idx ->
                    popupCard = null
                    onJumpToChapter(idx)
                },
                onOpenItems = { showItems = true },
            )
        }
    }

    if (showRegenerateConfirm) {
        AppAlertDialog(
            show = true,
            onDismissRequest = { showRegenerateConfirm = false },
            title = "重新生成伴读档案",
            text = "将忽略已有分析结果与块缓存，整本重新调用 AI 分析，长篇耗时较长。确定重新生成吗？",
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
// 主内容
// ---------------------------------------------------------------------------

@Composable
private fun ArchiveContent(
    state: BookArchiveUiState,
    archive: BookArchive,
    actions: ArchiveActions,
) {
    val tone = remember(archive.theme.hue) { ArchiveTone.of(archive.theme.hue) }
    val stageIdx = currentStage(state, archive)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp, 10.dp, 16.dp, 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") { HeaderCard(archive, state, tone, actions) }
        if (archive.stages.isNotEmpty()) {
            item(key = "rail") {
                StageRail(
                    archive = archive,
                    selected = stageIdx,
                    tone = tone,
                    onSelect = actions.selectStage,
                    onReanalyze = if (state.generating) null else actions.regenerateStage,
                )
            }
        }
        item(key = "tabs") {
            TabBar(
                tab = state.tab,
                tone = tone,
                onSelect = actions.selectTab,
                codexLabel = state.codex?.mainShelfName?.ifBlank { "藏经阁" } ?: "藏经阁",
            )
        }
        if (state.generating) {
            item(key = "progress") { ProgressBanner(state, tone) }
        }
        if (!state.notice.isNullOrBlank()) {
            item(key = "notice") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFFDF3E4))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = state.notice.orEmpty(),
                        fontSize = 11.5.sp,
                        color = Color(0xFF9A4A00),
                        lineHeight = 17.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (!state.generating) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "重试失败部分 ›",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF9A4A00),
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(Color(0x1F9A4A00))
                                .clickable { actions.retryFailed() }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
        if (archive.shortBlocks.isNotEmpty()) {
            item(key = "short") {
                val shortShown = archive.shortBlocks.take(4).joinToString("、") +
                    if (archive.shortBlocks.size > 4) " 等（共 ${archive.shortBlocks.size} 段）" else ""
                Text(
                    text = "已跳过 ${archive.shortBlocks.size} 段正文过短的区间（疑似预览残章，未调用 AI）：" +
                        shortShown,
                    fontSize = 11.5.sp,
                    color = Color(0xFF3D5670),
                    lineHeight = 17.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFEAF2FB))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        when (state.tab) {
            1 -> item(key = "chars") { CharacterList(archive, stageIdx, tone, actions, effectiveMode(state, archive)) }
            2 -> item(key = "rels") { RelationSection(archive, stageIdx, tone, state, actions) }
            3 -> timelineContent(archive, tone, actions)
            4 -> item(key = "codex") { CodexSection(state, archive, tone, actions) }
            else -> item(key = "stage") { StageOverview(archive, stageIdx, tone, state, actions) }
        }
    }
}

private fun currentStage(state: BookArchiveUiState, archive: BookArchive): Int {
    if (archive.stages.isEmpty()) return 0
    val idx = if (state.stageIndex in archive.stages.indices) state.stageIndex else archive.stages.lastIndex
    return idx.coerceIn(0, archive.stages.lastIndex)
}

@Composable
private fun HeaderCard(
    archive: BookArchive,
    state: BookArchiveUiState,
    tone: ArchiveTone,
    actions: ArchiveActions,
) {
    val total = archive.totalChapters.coerceAtLeast(1)
    val pct = (archive.analyzedTo.toFloat() / total).coerceIn(0f, 1f)
    val itemCount = remember(archive) { collectArchiveItems(archive).size }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(listOf(tone.strong, tone.deep)))
            .padding(16.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = state.bookName.ifBlank { "伴读档案" },
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    val hero = archive.theme.protagonist
                    val themeText = when {
                        archive.theme.semantic.isNotBlank() ->
                            "主题 · ${archive.theme.semantic}系 · 主角 $hero"
                        archive.theme.source == "cover" ->
                            "主题 · 书封取色 · 主角 $hero"
                        else -> "主题色 · 主角 $hero"
                    }
                    Text(themeText, color = Color.White.copy(alpha = 0.82f), fontSize = 11.sp)
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text("已整理 ${archive.analyzedTo} / ${archive.totalChapters} 章", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(2.dp))
                    Text("读到第 ${state.readChapter} 章", color = Color.White.copy(alpha = 0.78f), fontSize = 10.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "面板 · ${ModeLabels.of(effectiveMode(state, archive)).panel} ⇄",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .clickable { actions.cycleMode() }
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "物品总览 · $itemCount ›",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .clickable { actions.openItems() }
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color.White.copy(alpha = 0.22f))
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(pct)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Brush.horizontalGradient(listOf(tone.accent, Color.White)))
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (archive.analyzedTo < archive.totalChapters) {
                    Text(
                        "还有 ${archive.totalChapters - archive.analyzedTo} 章未整理",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "补全到最新 ›",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color.White.copy(alpha = 0.2f))
                            .clickable(enabled = !state.generating) { actions.refreshAll() }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                } else {
                    Text("全书已整理完", color = Color.White.copy(alpha = 0.8f), fontSize = 10.5.sp, modifier = Modifier.weight(1f))
                }
                Text(
                    "重新生成",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 10.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .clickable(enabled = !state.generating) { actions.requestRegenerate() }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun StageRail(
    archive: BookArchive,
    selected: Int,
    tone: ArchiveTone,
    onSelect: (Int) -> Unit,
    onReanalyze: (() -> Unit)? = null,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(archive.stages) { st ->
            val sel = st.index == selected
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (sel) tone.strong else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onSelect(st.index) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        st.name,
                        color = if (sel) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (st.open) {
                        Spacer(Modifier.width(4.dp))
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (sel) Color.White else tone.accent)
                        )
                    }
                }
                Text(
                    "第 ${st.from}–${st.to} 章",
                    color = if (sel) Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    fontSize = 10.sp,
                )
            }
        }
        if (onReanalyze != null) {
            item {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .clickable { onReanalyze() }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text("↻ 重分析本阶段", color = tone.strong, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    Text("只重跑该阶段 AI", color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun TabBar(tab: Int, tone: ArchiveTone, onSelect: (Int) -> Unit, codexLabel: String = "藏经阁") {
    val tabs = listOf("阶段", "人物", "关系", "时间线", codexLabel)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tabs.forEachIndexed { i, t ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (i == tab) tone.strong else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    t,
                    color = if (i == tab) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun ProgressBanner(state: BookArchiveUiState, tone: ArchiveTone) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(tone.soft)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            state.progress.ifBlank { "正在分析…" },
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = tone.strong,
            modifier = Modifier.weight(1f),
        )
        if (state.progressTotal > 0) {
            Text("${state.progressDone}/${state.progressTotal}", fontSize = 11.sp, color = tone.strong)
        }
    }
}

// ---------------------------------------------------------------------------
// 阶段速览（乙-1）
// ---------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StageOverview(
    archive: BookArchive,
    stageIdx: Int,
    tone: ArchiveTone,
    state: BookArchiveUiState,
    actions: ArchiveActions,
) {
    val stage = archive.stages.getOrNull(stageIdx)
    val hero = archive.protagonist
    val frame = effectiveFrame(state, archive)
    val mode = effectiveMode(state, archive)
    val labels = ModeLabels.of(mode)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (hero != null) {
            HeroCard(hero, archive, stageIdx, tone, frame, mode, labels, actions)
        }
        val allStageEvents = archive.eventsOfStage(stageIdx)
        val heroEvents = allStageEvents.filter { ev -> hero != null && ev.people.contains(hero.name) }
        val evs = heroEvents.ifEmpty { allStageEvents }.take(8)
        SectionCard(title = "${stage?.name ?: "本阶段"} · 本阶段事件", accent = tone.strong) {
            if (evs.isEmpty()) EmptyHint("这一阶段还没有记录到事件")
            evs.forEach { ev -> EventRow(ev, actions) }
            if (allStageEvents.size > evs.size) {
                Text(
                    "还有 ${allStageEvents.size - evs.size} 条，见「时间线」页",
                    color = tone.strong,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroCard(
    hero: ArchiveCharacter,
    archive: BookArchive,
    stageIdx: Int,
    tone: ArchiveTone,
    frame: Int,
    mode: String,
    labels: ModeLabels,
    actions: ArchiveActions,
) {
    val st = archive.stateOf(hero, stageIdx)
    val techs = st?.techs.orEmpty()
    val bag = st?.bag?.takeIf { it.isNotEmpty() } ?: st?.items.orEmpty()
    val rels = st?.rels.orEmpty()
    val stageEvCount = archive.eventsOfStage(stageIdx).count { ev -> ev.people.contains(hero.name) }
    val (slots, rest) = remember(bag, mode) { assignSlots(bag, mode) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(listOf(tone.deep, tone.strong.copy(alpha = 0.92f))))
            .padding(14.dp)
    ) {
        Column {
            // ---------- 人物条：头像（带主角框）+ 名字 + 身份 + 境界/地位 ----------
            Row(verticalAlignment = Alignment.CenterVertically) {
                HeroAvatar(
                    name = hero.name,
                    hue = hero.hue,
                    sat = hero.sat / 100f,
                    light = hero.light / 100f,
                    frame = frame,
                    size = 76.dp,
                    onClick = { actions.cycleFrame() },
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(hero.name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "主角 · ${FRAME_NAMES[frame]}",
                            color = tone.deep,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Black,
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(Color(0xFFF3DE9E))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    val role = st?.identity?.takeIf { it.isNotBlank() } ?: hero.role.ifBlank { "主角" }
                    Text(
                        role,
                        color = Color.White.copy(alpha = 0.86f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(5.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(labels.realm, color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                        Spacer(Modifier.width(6.dp))
                        val realmText = st?.realm?.takeIf { it.isNotBlank() } ?: "尚未记录"
                        Text(
                            realmText,
                            color = Color(0xFFFFE6A8),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Black,
                        )
                        if ((st?.realmChapter ?: 0) > 0) {
                            Spacer(Modifier.width(5.dp))
                            Text("第${st?.realmChapter}章", color = Color.White.copy(alpha = 0.55f), fontSize = 10.sp)
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${labels.panel} · ${labels.panelHint}",
                        color = Color.White.copy(alpha = 0.48f),
                        fontSize = 9.sp,
                    )
                }
            }

            // ---------- 3×2 槽位（装备格 / 随身格） ----------
            Spacer(Modifier.height(12.dp))
            slots.chunked(3).forEachIndexed { rowIdx, row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    row.forEach { (slotName, item) ->
                        SlotTile(
                            slotName = slotName,
                            item = item,
                            art = actions.art,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (item != null) {
                                    actions.openCard(itemCard(item, hero, actions.itemHistory(item.name)), hero)
                                }
                            },
                        )
                    }
                }
                if (rowIdx == 0) Spacer(Modifier.height(7.dp))
            }

            // ---------- 功法 / 本事 ----------
            Spacer(Modifier.height(11.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${labels.tech} · ${techs.size}",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(6.dp))
                Text("点开看层数与介绍", color = Color.White.copy(alpha = 0.4f), fontSize = 9.sp)
            }
            Spacer(Modifier.height(6.dp))
            if (techs.isEmpty()) {
                Text("暂无记录", color = Color.White.copy(alpha = 0.45f), fontSize = 11.sp)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    techs.forEach { t ->
                        Row(
                            modifier = Modifier
                                .padding(bottom = 6.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.12f))
                                .clickable { actions.openCard(techCard(t, hero, labels.tech), hero) }
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(t.name, color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            if (t.level.isNotBlank()) {
                                Spacer(Modifier.width(5.dp))
                                Text(t.level, color = Color(0xFFFFD98A), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            if (t.prevLevel.isNotBlank() && t.prevLevel != t.level) {
                                Spacer(Modifier.width(4.dp))
                                Text("↑${t.prevLevel}", color = Color(0xFF9BE29B), fontSize = 9.sp)
                            }
                        }
                    }
                }
            }

            // ---------- 三项真实计数（不编造战力数字） ----------
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                StatTile(labels.tech, "${techs.size}", Modifier.weight(1f))
                StatTile(labels.item, "${bag.size}", Modifier.weight(1f))
                StatTile("本阶段事件", "$stageEvCount", Modifier.weight(1f))
            }

            // ---------- 未上格的物品条 ----------
            if (rest.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "物品 · ${rest.size}",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("点开看介绍", color = Color.White.copy(alpha = 0.4f), fontSize = 9.sp)
                }
                Spacer(Modifier.height(5.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rest.forEach { it2 -> BagChip(it2, hero, actions) }
                }
            }

            // ---------- 本阶段关系变化 ----------
            if (rels.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "本阶段关系变化 · ${rels.size}",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                rels.take(5).forEach { r ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { actions.openCard(relChangeCard(r, hero), hero) }
                            .padding(vertical = 2.dp),
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(relColor(r.kind)))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${r.other} · ${r.kind} · ${relChangeLabel(r.change)}",
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 11.5.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("第${r.chapter}章", color = Color.White.copy(alpha = 0.5f), fontSize = 9.5.sp)
                    }
                }
            }
        }
    }
}

/** 装备/随身格子：品阶色描边 + 星级 + 品阶角标 + 图标/专属图 + 名称 + 槽位名。 */
@Composable
private fun SlotTile(
    slotName: String,
    item: ItemState?,
    art: ArchiveArtState,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    if (item == null) {
        Column(
            modifier = modifier
                .height(86.dp)
                .clip(shape)
                .background(Color(0xFF1E1A2B).copy(alpha = 0.55f))
                .border(1.dp, Color(0xFF4A4159), shape)
                .padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("＋", color = Color(0xFF7A6F92), fontSize = 18.sp)
            Text("$slotName · 空", color = Color(0xFF8F83A4), fontSize = 8.5.sp)
        }
        return
    }
    val g = gradeStyleOf(item)
    val key = artKeyOf(item.name)
    val artUri = art.images[key]
    val generating = art.generating[key] == true
    Box(
        modifier = modifier
            .height(86.dp)
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF2B2639), Color(0xFF181522))))
            .border(1.5.dp, g.border, shape)
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 8.dp, bottom = 3.dp, start = 2.dp, end = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ItemVisual(
                glyph = glyphOf(item),
                seal = item.name.take(1),
                grade = g,
                artUri = artUri,
                generating = generating,
                modifier = Modifier.size(40.dp),
                radius = 9.dp,
                glyphSize = 24.dp,
                sealFont = 18.sp,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                item.name,
                color = g.light,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 3.dp),
            )
            Text(
                if (generating) "AI 生成中…" else slotName,
                color = Color(0xFF8F83A4),
                fontSize = 7.5.sp,
                maxLines = 1,
            )
        }
        Text(
            g.stars,
            color = Color(0xFFFFD76A),
            fontSize = 6.5.sp,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 5.dp, top = 4.dp),
        )
        Text(
            g.name,
            color = g.light,
            fontSize = 7.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 5.dp, top = 4.dp),
        )
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.09f))
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
        Text(label, color = Color.White.copy(alpha = 0.55f), fontSize = 8.5.sp)
    }
}

@Composable
private fun BagChip(item: ItemState, hero: ArchiveCharacter, actions: ArchiveActions) {
    val g = gradeStyleOf(item)
    val key = artKeyOf(item.name)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(Color.White.copy(alpha = 0.10f))
            .clickable { actions.openCard(itemCard(item, hero, actions.itemHistory(item.name)), hero) }
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ItemVisual(
            glyph = glyphOf(item),
            seal = item.name.take(1),
            grade = g,
            artUri = actions.art.images[key],
            generating = actions.art.generating[key] == true,
            modifier = Modifier.size(18.dp),
            radius = 5.dp,
            glyphSize = 12.dp,
            sealFont = 9.sp,
        )
        Spacer(Modifier.width(4.dp))
        Text(
            item.name,
            color = Color.White.copy(alpha = 0.92f),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

// ---------------------------------------------------------------------------
// 人物
// ---------------------------------------------------------------------------

@Composable
private fun CharacterList(
    archive: BookArchive,
    stageIdx: Int,
    tone: ArchiveTone,
    actions: ArchiveActions,
    mode: String,
) {
    val labels = ModeLabels.of(mode)
    val hero = archive.protagonist
    val core = archive.characters.filter { it.tier >= 2 }
    val l1 = archive.characters.filter { it.tier == 1 }
    val l0 = archive.characters.filter { it.tier <= 0 }
    var showOthers by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(title = "核心人物 · ${core.size}", accent = tone.strong) {
            core.forEach { c ->
                CharRow(c, archive, stageIdx, tone, c.name == hero?.name, labels) { actions.openChar(c.name) }
            }
            if (core.isEmpty()) EmptyHint("还没有识别到核心人物")
        }
        if (l1.isNotEmpty()) {
            SectionCard(title = "重点人物 · ${l1.size}", accent = tone.accent) {
                l1.forEach { c ->
                    CharRow(c, archive, stageIdx, tone, false, labels) { actions.openChar(c.name) }
                }
            }
        }
        if (l0.isNotEmpty()) {
            SectionCard(title = "其他人物 · ${l0.size}", accent = Color(0xFF9A938D)) {
                if (!showOthers) {
                    Text(
                        "展开查看 ${l0.size} 位其他人物（轻卡）",
                        color = tone.strong,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { showOthers = true }.padding(vertical = 4.dp),
                    )
                } else {
                    l0.forEach { c ->
                        CharRow(c, archive, stageIdx, tone, false, labels) { actions.openChar(c.name) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CharRow(
    c: ArchiveCharacter,
    archive: BookArchive,
    stageIdx: Int,
    tone: ArchiveTone,
    heroFlag: Boolean,
    labels: ModeLabels,
    onClick: () -> Unit,
) {
    val st = archive.stateOf(c, stageIdx)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CharAvatar(c, 44.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, fontSize = 14.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onSurface)
                if (heroFlag) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "主角",
                        color = Color.White,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(tone.strong)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                if (c.relKind.isNotBlank()) {
                    Spacer(Modifier.width(5.dp))
                    Text(c.relKind, color = relColor(c.relKind), fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                }
            }
            val sub = listOfNotNull(
                (st?.identity?.takeIf { it.isNotBlank() } ?: c.role.takeIf { it.isNotBlank() }),
                st?.realm?.takeIf { it.isNotBlank() }?.let { "${labels.realm} $it" },
                st?.techs?.takeIf { it.isNotEmpty() }?.let { "${labels.tech} ${it.size}" },
            ).joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(
                    sub,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Text("›", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
    }
}

// ---------------------------------------------------------------------------
// 人物档案（P1 阶段卡 / P3 流水）
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CharProfileOverlay(
    archive: BookArchive,
    name: String,
    state: BookArchiveUiState,
    frame: Int,
    actions: ArchiveActions,
) {
    val c = archive.characters.firstOrNull { it.name == name } ?: return
    val tone = remember(archive.theme.hue) { ArchiveTone.of(archive.theme.hue) }
    val labels = ModeLabels.of(effectiveMode(state, archive))
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TopBarNavigationButton(onClick = actions.closeChar)
                Text(
                    c.name,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Black,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(3.dp),
                ) {
                    listOf("阶段卡", "流水").forEachIndexed { i, label ->
                        val sel = state.charMode == i
                        Text(
                            label,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (sel) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(if (sel) tone.strong else Color.Transparent)
                                .clickable { actions.setCharMode(i) }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "char-header") { CharHeaderCard(c, archive, state, tone, frame, actions, labels) }
                if (state.charMode == 1 || c.states.isEmpty()) {
                    val evs = archive.eventsOf(c.name)
                    item(key = "char-flow") {
                        SectionCard(title = "事件流水 · ${evs.size}", accent = tone.strong) {
                            if (evs.isEmpty()) EmptyHint("还没有记录到与 TA 相关的事件")
                            evs.forEach { ev -> EventRow(ev, actions) }
                        }
                    }
                } else {
                    items(c.states, key = { "st-${it.stage}" }) { st ->
                        val stage = archive.stages.getOrNull(st.stage)
                        StageStateCard(st, stage, tone, c, actions, labels)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharHeaderCard(
    c: ArchiveCharacter,
    archive: BookArchive,
    state: BookArchiveUiState,
    tone: ArchiveTone,
    frame: Int,
    actions: ArchiveActions,
    labels: ModeLabels,
) {
    val heroFlag = c.name == archive.protagonist?.name
    val stageIdx = currentStage(state, archive)
    val st = archive.stateOf(c, stageIdx)
    val role = st?.identity?.takeIf { it.isNotBlank() } ?: c.role
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(listOf(tone.deep, tone.strong)))
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (heroFlag) {
                HeroAvatar(c.name, c.hue, c.sat / 100f, c.light / 100f, frame, 84.dp)
            } else {
                CharAvatar(c, 76.dp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.name, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Black)
                    Spacer(Modifier.width(6.dp))
                    val tag = when {
                        heroFlag -> "主角"
                        c.tier >= 2 -> "核心人物"
                        c.tier == 1 -> "重点人物"
                        else -> "其他人物"
                    }
                    Text(
                        tag,
                        color = tone.deep,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color(0xFFF3DE9E))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (role.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(role, color = Color.White.copy(alpha = 0.88f), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (c.semantic.isNotBlank() && c.semantic != "无") PillSmall("属性 · ${c.semantic}")
                    if (c.temperament.isNotBlank()) PillSmall("气质 · ${c.temperament}")
                    if (c.relKind.isNotBlank()) PillSmall("与主角 · ${c.relKind}")
                    if (!st?.realm.isNullOrBlank()) {
                        Box(
                            modifier = Modifier.clickable {
                                st?.let { actions.openCard(realmCard(it, c, labels.realm), c) }
                            }
                        ) {
                            PillSmall("${labels.realm} · ${st?.realm}", Color(0xFFFFE6A8))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PillSmall(text: String, color: Color = Color.White) {
    Text(
        text,
        color = color,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(bottom = 4.dp)
            .clip(RoundedCornerShape(99.dp))
            .background(Color.White.copy(alpha = 0.16f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StageStateCard(
    st: StageState,
    stage: ArchiveStage?,
    tone: ArchiveTone,
    owner: ArchiveCharacter?,
    actions: ArchiveActions,
    labels: ModeLabels,
) {
    val empty = st.realm.isBlank() && st.techs.isEmpty() && st.items.isEmpty() && st.rels.isEmpty() && st.bag.isEmpty()
    SectionCard(
        title = "${stage?.name ?: "第 ${st.stage + 1} 阶段"} · 第 ${stage?.from ?: "?"}–${stage?.to ?: "?"} 章",
        accent = tone.strong,
    ) {
        if (st.realm.isNotBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { actions.openCard(realmCard(st, owner, labels.realm), owner) }
                    .padding(bottom = 6.dp, top = 2.dp, end = 8.dp),
            ) {
                LabelChip(labels.realm, tone)
                Text(st.realm, fontSize = 13.sp, fontWeight = FontWeight.Black, color = tone.strong)
                if (st.realmChapter > 0) {
                    Text("  第${st.realmChapter}章突破", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (st.techs.isNotEmpty()) {
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(bottom = 2.dp)) {
                LabelChip(labels.tech, tone)
                FlowRow(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    st.techs.forEach { t ->
                        TechChipLight(t, tone) { actions.openCard(techCard(t, owner, labels.tech), owner) }
                    }
                }
            }
        }
        if (st.items.isNotEmpty()) {
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(bottom = 2.dp)) {
                LabelChip(labels.item, tone)
                FlowRow(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    st.items.forEach { item ->
                        ItemChipLight(item, tone) { actions.openCard(itemCard(item, owner, actions.itemHistory(item.name)), owner) }
                    }
                }
            }
        }
        if (st.rels.isNotEmpty()) {
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(bottom = 2.dp)) {
                LabelChip("关系", tone)
                Column(Modifier.weight(1f)) {
                    st.rels.forEach { r ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { actions.openCard(relChangeCard(r, owner), owner) }
                                .padding(bottom = 4.dp),
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(relColor(r.kind)))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "${r.other} · ${r.kind}（${relChangeLabel(r.change)}）",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text("第${r.chapter}章", fontSize = 9.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (st.bag.isNotEmpty()) {
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(bottom = 2.dp)) {
                LabelChip("持有", tone)
                FlowRow(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    st.bag.take(12).forEach { item ->
                        ItemChipLight(item.copy(act = "得"), tone) { actions.openCard(itemCard(item, owner, actions.itemHistory(item.name)), owner) }
                    }
                    if (st.bag.size > 12) {
                        Text(
                            "等 ${st.bag.size} 件",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
        if (empty) EmptyHint("本阶段没有记录到状态变化")
    }
}

@Composable
private fun TechChipLight(t: TechState, tone: ArchiveTone, onClick: () -> Unit = {}) {
    Row(
        modifier = Modifier
            .padding(bottom = 5.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(tone.soft)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(t.name, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = tone.strong)
        if (t.level.isNotBlank()) {
            Text("  ${t.level}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = tone.accent)
        }
        if (t.prevLevel.isNotBlank() && t.prevLevel != t.level) {
            Text("  ↑自${t.prevLevel}", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ItemChipLight(item: ItemState, tone: ArchiveTone, onClick: () -> Unit = {}) {
    val gained = item.act == "得" || item.act.isBlank()
    Text(
        text = item.name + (if (item.kind.isNotBlank()) " · ${item.kind}" else "") + (if (gained) "" else "（${item.act}）"),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = if (gained) tone.strong else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(bottom = 5.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (gained) tone.soft else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

// ---------------------------------------------------------------------------
// 关系（R1 关系图 / R2 清单）
// ---------------------------------------------------------------------------

@Composable
private fun RelationSection(
    archive: BookArchive,
    stageIdx: Int,
    tone: ArchiveTone,
    state: BookArchiveUiState,
    actions: ArchiveActions,
) {
    val stage = archive.stages.getOrNull(stageIdx)
    val rels = archive.activeRelations(stageIdx)
    val frame = effectiveFrame(state, archive)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(99.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(3.dp),
        ) {
            listOf("关系图", "清单").forEachIndexed { i, label ->
                val sel = state.relMode == i
                Text(
                    label,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (sel) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(if (sel) tone.strong else Color.Transparent)
                        .clickable { actions.setRelMode(i) }
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                )
            }
        }
        if (state.relMode == 0) {
            RelationGraphCard(archive, rels, stage, stageIdx, tone, state, frame, actions)
        } else {
            RelationListCard(archive, rels, stage, tone, actions)
        }
    }
}

@Composable
private fun RelationGraphCard(
    archive: BookArchive,
    rels: List<ArchiveRelation>,
    stage: ArchiveStage?,
    stageIdx: Int,
    tone: ArchiveTone,
    state: BookArchiveUiState,
    frame: Int,
    actions: ArchiveActions,
) {
    val heroName = archive.protagonist?.name.orEmpty()
    val center = state.relCenter?.takeIf { n -> archive.characters.any { it.name == n } }
        ?: heroName.takeIf { it.isNotBlank() }
    if (center == null) {
        SectionCard(title = "关系图", accent = tone.strong) { EmptyHint("还没有记录到人物关系") }
        return
    }
    val centerChar = archive.characters.firstOrNull { it.name == center }
    fun relOf(x: String, y: String): ArchiveRelation? = rels.firstOrNull {
        (it.a == x && it.b == y) || (it.a == y && it.b == x)
    }
    val nodes = rels.mapNotNull { r ->
        when {
            r.a == center -> r.b
            r.b == center -> r.a
            else -> null
        }
    }.distinct().mapNotNull { n -> archive.characters.firstOrNull { it.name == n } }
        .sortedWith(compareByDescending<ArchiveCharacter> { it.tier }.thenByDescending { it.score })
        .take(11)

    SectionCard(title = "关系图 · ${centerChar?.name ?: center} 的关系", accent = tone.strong) {
        if (nodes.isEmpty()) {
            EmptyHint("这个阶段还没有与 ${centerChar?.name ?: center} 相关的人物关系")
        } else {
            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .height(340.dp)
            ) {
                val w = maxWidth
                val h = maxHeight
                val cx = w / 2
                val cy = h / 2
                val rx = (w / 2) - 46.dp
                val ry = (h / 2) - 48.dp
                Canvas(Modifier.fillMaxSize()) {
                    nodes.forEachIndexed { i, c ->
                        val ang = Math.toRadians(-90.0 + i * 360.0 / nodes.size)
                        val px = cx.toPx() + rx.toPx() * cos(ang).toFloat()
                        val py = cy.toPx() + ry.toPx() * sin(ang).toFloat()
                        val rel = relOf(center, c.name)
                        val kind = rel?.kind.orEmpty()
                        val col = relColor(kind)
                        val path = Path().apply {
                            moveTo(cx.toPx(), cy.toPx())
                            lineTo(px, py)
                        }
                        drawPath(
                            path = path,
                            color = col.copy(alpha = 0.72f),
                            alpha = 1f,
                            style = Stroke(
                                width = if (kind.contains("仇")) 2.6.dp.toPx() else 1.8.dp.toPx(),
                                cap = StrokeCap.Round,
                                pathEffect = if (kind.contains("仇")) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null,
                            ),
                        )
                    }
                }
                centerChar?.let { cc ->
                    NodeView(
                        c = cc,
                        isCenter = true,
                        isHero = cc.name == archive.protagonist?.name,
                        frame = frame,
                        kind = "",
                        isNew = false,
                        onClick = { actions.setRelCenter(null) },
                        modifier = Modifier.offset(x = cx - 30.dp, y = cy - 34.dp),
                    )
                }
                nodes.forEachIndexed { i, c ->
                    val ang = -90.0 + i * 360.0 / nodes.size
                    val x = cx + rx * cos(Math.toRadians(ang)).toFloat()
                    val y = cy + ry * sin(Math.toRadians(ang)).toFloat()
                    val rel = relOf(center, c.name)
                    val isNew = rel != null && stage != null && rel.since >= stage.from
                    NodeView(
                        c = c,
                        isCenter = false,
                        isHero = false,
                        frame = frame,
                        kind = rel?.kind.orEmpty(),
                        isNew = isNew,
                        onClick = { actions.setRelCenter(if (center == c.name) null else c.name) },
                        modifier = Modifier.offset(x = x - 30.dp, y = y - 34.dp),
                    )
                }
            }
            Text(
                "点任意节点把它设为中心；再点一次回到 ${heroName.ifBlank { "主角" }}",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun NodeView(
    c: ArchiveCharacter,
    isCenter: Boolean,
    isHero: Boolean,
    frame: Int,
    kind: String,
    isNew: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.width(60.dp), contentAlignment = Alignment.TopCenter) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.clickable(onClick = onClick),
        ) {
            when {
                isCenter && isHero -> HeroAvatar(
                    name = c.name,
                    hue = c.hue,
                    sat = c.sat / 100f,
                    light = c.light / 100f,
                    frame = frame,
                    size = 56.dp,
                )
                isCenter -> CharAvatar(c, 52.dp)
                else -> CharAvatar(c, 44.dp)
            }
            Text(
                c.name,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (kind.isNotBlank()) {
                Text(kind, fontSize = 8.5.sp, color = relColor(kind), fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        if (isNew) {
            Text(
                "新",
                color = Color.White,
                fontSize = 8.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .clip(CircleShape)
                    .background(Color(0xFFD9482B))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}

@Composable
private fun RelationListCard(
    archive: BookArchive,
    rels: List<ArchiveRelation>,
    stage: ArchiveStage?,
    tone: ArchiveTone,
    actions: ArchiveActions,
) {
    val groups = rels.groupBy { it.kind.ifBlank { "其他" } }
        .entries.sortedWith(compareByDescending<Map.Entry<String, List<ArchiveRelation>>> { e -> e.value.size }.thenBy { it.key })
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (groups.isEmpty()) {
            SectionCard(title = "关系清单", accent = tone.strong) { EmptyHint("这个阶段还没有记录到人物关系") }
        }
        groups.forEach { (kind, list) ->
            SectionCard(title = "$kind · ${list.size}", accent = relColor(kind)) {
                list.forEach { r ->
                    val fresh = stage != null && r.since >= stage.from
                    val dead = !r.active
                    val ca = archive.characters.firstOrNull { it.name == r.a }
                    val cb = archive.characters.firstOrNull { it.name == r.b }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { actions.openCard(relationCard(r, stage), null) }
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                            if (ca != null) {
                                CharAvatar(
                                    ca, 30.dp,
                                    modifier = Modifier.clickable { actions.openChar(ca.name) },
                                )
                            }
                            Text(r.a, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(horizontal = 5.dp))
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(1.dp)
                                    .background(relColor(kind).copy(alpha = 0.55f))
                            )
                            Text(r.b, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(horizontal = 5.dp))
                            if (cb != null) {
                                CharAvatar(
                                    cb, 30.dp,
                                    modifier = Modifier.clickable { actions.openChar(cb.name) },
                                )
                            }
                        }
                        Text(
                            buildString {
                                append("第${r.since}章起")
                                if (dead) append(" · 第${r.until}章已断")
                                if (fresh) append(" · 本阶段新")
                                if (r.note.isNotBlank()) append(" · ${r.note}")
                            },
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 时间线
// ---------------------------------------------------------------------------

private fun androidx.compose.foundation.lazy.LazyListScope.timelineContent(
    archive: BookArchive,
    tone: ArchiveTone,
    actions: ArchiveActions,
) {
    archive.stages.forEach { st ->
        item(key = "tl-head-${st.index}") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Box(
                    Modifier
                        .width(3.dp)
                        .height(13.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(tone.strong)
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    "${st.name} · 第 ${st.from}–${st.to} 章",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Black,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        val evs = archive.eventsOfStage(st.index)
        if (evs.isEmpty()) {
            item(key = "tl-empty-${st.index}") {
                Text(
                    "暂无事件记录",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        } else {
            items(
                items = evs,
                key = { ev -> "ev-${st.index}-${ev.chapter}-${ev.text.hashCode()}" },
            ) { ev ->
                EventRow(
                    ev = ev,
                    actions = actions,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(14.dp)),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 通用小件
// ---------------------------------------------------------------------------

@Composable
private fun SectionCard(
    title: String,
    accent: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                RoundedCornerShape(18.dp),
            )
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(3.dp)
                    .height(13.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
            )
            Spacer(Modifier.width(7.dp))
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onSurface)
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun LabelChip(text: String, tone: ArchiveTone) {
    Text(
        text,
        color = tone.strong,
        fontSize = 10.sp,
        fontWeight = FontWeight.Black,
        modifier = Modifier
            .padding(end = 8.dp, top = 2.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(tone.soft)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun EmptyHint(text: String) {
    Text(
        text,
        fontSize = 11.5.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
        modifier = Modifier.padding(vertical = 6.dp),
    )
}

@Composable
private fun EventRow(
    ev: ArchiveEvent,
    actions: ArchiveActions,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { actions.openCard(eventCard(ev), null) }
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            ev.type.ifBlank { "事件" },
            color = Color.White,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(eventColor(ev.type))
                .padding(horizontal = 5.dp, vertical = 2.dp),
        )
        Text(
            "第${ev.chapter}章",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 5.dp, top = 2.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = ev.text,
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurface,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f),
        )
        Text(
            "›",
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.padding(start = 4.dp, top = 1.dp),
        )
    }
}

private fun eventColor(type: String): Color = when {
    type.contains("突破") -> Color(0xFFC77D2B)
    type.contains("习得") || type.contains("功法") -> Color(0xFF3B6EA8)
    type.contains("获得") || type.contains("得到") -> Color(0xFF2E7D4F)
    type.contains("失去") || type.contains("损") -> Color(0xFF7A6A5E)
    type.contains("结识") || type.contains("加入") -> Color(0xFF2F8F8A)
    type.contains("反目") || type.contains("仇") || type.contains("叛") -> Color(0xFFB3261E)
    type.contains("战斗") || type.contains("战") -> Color(0xFFA23B2A)
    else -> Color(0xFF8A817B)
}

private fun relChangeLabel(change: String): String = when (change) {
    "新" -> "新结识"
    "变" -> "关系变化"
    "断" -> "已断"
    else -> change.ifBlank { "关系" }
}

// ---------------------------------------------------------------------------
// 空态 / 错误 / 生成中
// ---------------------------------------------------------------------------

@Composable
private fun GeneratingView(state: BookArchiveUiState) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AppCircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(
            state.progress.ifBlank { "准备中…" },
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (state.progressTotal > 0) {
            Spacer(Modifier.height(8.dp))
            Text(
                "${state.progressDone} / ${state.progressTotal}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "首次整理按已读章节逐块分析；之后每读完 10 章会在后台自动接着总结",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            lineHeight = 17.sp,
        )
    }
}

@Composable
private fun ErrorView(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            message,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "重试",
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(99.dp))
                .background(MaterialTheme.colorScheme.primary)
                .clickable { onRetry() }
                .padding(horizontal = 22.dp, vertical = 9.dp),
        )
    }
}


/** 系统里有没有能接收纯文本分享的 App（模拟器/精简系统可能没有）。 */
private fun hasTextShareTarget(ctx: Context): Boolean = runCatching {
    val probe = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(android.content.Intent.EXTRA_TEXT, "x")
    }
    ctx.packageManager.queryIntentActivities(probe, 0).isNotEmpty()
}.getOrDefault(false)

/** 把导出的 Markdown 写入公共下载目录 Download/阅读MD3导出（Android 10+ 走 MediaStore，无需存储权限）。 */
private fun saveArchiveExportToDownloads(ctx: Context, name: String, md: String): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "text/markdown")
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/阅读MD3导出")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
    ctx.contentResolver.openOutputStream(uri)?.use { os ->
        os.write(md.toByteArray(Charsets.UTF_8))
    } ?: return false
    return true
}

/** 把导出的伴读档案长图写入 Download/阅读MD3导出（Android 10+ MediaStore）。 */
private fun saveArchiveImageToDownloads(ctx: Context, name: String, bitmap: android.graphics.Bitmap): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "image/jpeg")
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/阅读MD3导出")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
    ctx.contentResolver.openOutputStream(uri)?.use { os ->
        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, os)
    } ?: return false
    return true
}
