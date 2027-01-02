package io.legado.app.ui.book.archive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.domain.model.BookArchive
import io.legado.app.domain.model.BookCodex
import io.legado.app.domain.model.CodexEntry
import io.legado.app.domain.model.CodexPresets

/**
 * 档案页「藏经阁」页签：题材自适应命名（藏经阁 / 异能阁 / 法师塔 / 灰雾之上 / 灵兽谱 / 轮回手册 …）。
 * 列表按书架筛选 + 搜索；点词条看详情（能力 / 阶梯 / 上限 / 条件 / 题材字段 / 关系 / 人物 / 出现章节）。
 */
@Composable
internal fun CodexSection(
    state: BookArchiveUiState,
    archive: BookArchive,
    tone: ArchiveTone,
    actions: ArchiveActions,
) {
    val codex = state.codex
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CodexHeader(state, codex, tone, actions)
        when {
            codex != null && codex.entries.isNotEmpty() -> CodexBrowser(codex, archive.theme.protagonist, tone, actions)
            codex != null -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(14.dp),
            ) {
                Text(
                    text = if (state.codexGenerating) {
                        state.codexProgress.ifBlank { "正在整理设定词条…" }
                    } else {
                        "这本书还没有整理到体系设定词条。可以继续往后读，或点右上角「补全到最新」再整理一次。"
                    },
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CodexHeader(
    state: BookArchiveUiState,
    codex: BookCodex?,
    tone: ArchiveTone,
    actions: ArchiveActions,
) {
    val title = codex?.mainShelfName?.ifBlank { "藏经阁" } ?: "藏经阁"
    val sub = if (codex != null) {
        buildString {
            append(CodexPresets.typeLabel(codex.system.type)).append("体系")
            codex.system.name.takeIf { it.isNotBlank() && it != "${CodexPresets.typeLabel(codex.system.type)}体系" }?.let { append(" · ").append(it) }
            append(" · ").append(codex.entries.size).append(" 条词条")
            append(" · 已整理至第 ").append(codex.analyzedTo).append(" 章")
        }
    } else {
        "AI 从正文提取本书的功法 / 异能 / 法术 / 途径 / 灵兽 / 副本等设定，按题材自动成阁"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Black,
                    color = tone.strong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = sub,
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 15.sp,
                )
            }
            if (!state.codexGenerating) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (codex == null) "开始整理" else "补全到最新",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(tone.strong)
                        .clickable { actions.refreshCodex() }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                )
            }
        }
        if (codex != null && codex.system.note.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = codex.system.note,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.codexGenerating) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = state.codexProgress.ifBlank { "正在整理设定…" },
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = tone.strong,
            )
        }
        if (!state.codexError.isNullOrBlank() && !state.codexGenerating) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = state.codexError,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = Color(0xFF9A4A00),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "重试 ›",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF9A4A00),
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(Color(0x1F9A4A00))
                        .clickable { actions.refreshCodex() }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun CodexBrowser(
    codex: BookCodex,
    hero: String,
    tone: ArchiveTone,
    actions: ArchiveActions,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var shelfFilter by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var viewMode by rememberSaveable { mutableStateOf("list") }
    val shelves = remember(codex) { codex.shelvesWithEntries().ifEmpty { codex.shelves } }
    val filtered = remember(codex, query, shelfFilter) {
        val q = query.trim()
        codex.entries.filter { e ->
            (shelfFilter.isBlank() || e.shelf == shelfFilter) &&
                (q.isEmpty() || e.name.contains(q, true) || e.aliases.any { it.contains(q, true) } ||
                    e.category.contains(q, true) || e.summary.contains(q, true) ||
                    e.abilities.any { it.name.contains(q, true) } || e.people.any { it.who.contains(q, true) })
        }
    }
    val limit = 60
    val shown = if (expanded) filtered else filtered.take(limit)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CodexChip(
            label = "列表",
            selected = viewMode == "list",
            tone = tone,
            onClick = { viewMode = "list" },
        )
        CodexChip(
            label = "图谱",
            selected = viewMode == "graph",
            tone = tone,
            onClick = { viewMode = "graph" },
        )
        CodexChip(
            label = "全部 ${codex.entries.size}",
            selected = shelfFilter.isBlank(),
            tone = tone,
            onClick = { shelfFilter = ""; expanded = false },
        )
        shelves.forEach { s ->
            val n = codex.entries.count { it.shelf == s.id }
            CodexChip(
                label = "${s.name} $n",
                selected = shelfFilter == s.id,
                tone = tone,
                onClick = { shelfFilter = if (shelfFilter == s.id) "" else s.id; expanded = false },
            )
        }
    }

    BasicTextField(
        value = query,
        onValueChange = { query = it; expanded = false },
        singleLine = true,
        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp),
        cursorBrush = SolidColor(tone.strong),
        modifier = Modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = "搜索词条名 / 别名 / 能力 / 人物…",
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        fontSize = 12.5.sp,
                    )
                }
                inner()
            }
        },
    )

    if (filtered.isEmpty()) {
        Text(
            text = "没有符合条件的词条",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 12.dp),
        )
    } else if (viewMode == "graph") {
        CodexGraph(codex, filtered, tone, hero) { actions.openCodexEntry(it) }
    } else {
        shown.forEach { e ->
            CodexRow(e, codex, hero, tone) { actions.openCodexEntry(e) }
        }
        if (!expanded && filtered.size > limit) {
            Text(
                text = "展开全部 ${filtered.size} 条 ›",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = tone.strong,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(tone.soft.copy(alpha = 0.5f))
                    .clickable { expanded = true }
                    .padding(vertical = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun CodexChip(label: String, selected: Boolean, tone: ArchiveTone, onClick: () -> Unit) {
    Text(
        text = label,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(if (selected) tone.strong else MaterialTheme.colorScheme.surfaceVariant)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
internal fun CodexRow(
    e: CodexEntry,
    codex: BookCodex,
    hero: String,
    tone: ArchiveTone,
    onClick: () -> Unit,
) {
    val unit = codex.shelfOf(e.shelf)?.unit?.ifBlank { CodexPresets.shelfUnit(e.shelf) } ?: CodexPresets.shelfUnit(e.shelf)
    val ladder = codex.system.ladder.ifBlank { CodexPresets.defaultLadder(codex.system.type) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tone.soft),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = e.name.take(1),
                color = tone.strong,
                fontSize = 17.sp,
                fontWeight = FontWeight.Black,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = e.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (e.category.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = e.category,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = tone.strong,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(tone.soft)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            val meta = buildList {
                add(unit)
                if (e.group.isNotBlank()) add(e.group)
                if (e.abilities.isNotEmpty()) add("能力 ${e.abilities.size}")
                if (e.tiers.isNotEmpty()) add("$ladder ${e.tiers.size}")
                if (e.ceiling.isNotBlank()) add("上限 ${e.ceiling.take(12)}")
            }.joinToString(" · ")
            Text(
                text = meta,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (e.summary.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = e.summary,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (e.people.isNotEmpty()) {
                val ppl = e.people.sortedBy { if (it.who == hero) 0 else 1 }.take(3).joinToString("、") { p ->
                    p.who + if (p.level.isNotBlank()) "（${p.level}）" else ""
                }
                Text(
                    text = "修习 " + ppl + if (e.people.size > 3) " 等 ${e.people.size} 人" else "",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), fontSize = 16.sp)
    }
}

private fun normName(raw: String): String =
    raw.trim().lowercase().replace(" ", "").replace("\u3000", "")

/** 体系图谱：阶梯总览 + 按相邻途径组（或书架）分组的词条节点，关系画成可点跳词条的连线标签。 */
@Composable
private fun CodexGraph(
    codex: BookCodex,
    entries: List<CodexEntry>,
    tone: ArchiveTone,
    hero: String,
    onOpen: (CodexEntry) -> Unit,
) {
    val index = remember(codex) {
        HashMap<String, CodexEntry>().apply {
            codex.entries.forEach { e ->
                put(normName(e.name), e)
                e.aliases.forEach { a -> putIfAbsent(normName(a), e) }
            }
        }
    }
    val ladder = codex.system.ladder.ifBlank { CodexPresets.defaultLadder(codex.system.type) }
    val richest = remember(entries) { entries.filter { it.tiers.size >= 2 }.maxByOrNull { it.tiers.size } }
    val grouped = remember(entries) {
        entries.groupBy { e ->
            e.group.trim().ifBlank {
                codex.shelfOf(e.shelf)?.name?.ifBlank { null }
                    ?: CodexPresets.shelfName(e.shelf).ifBlank { "未归类" }
            }
        }
    }
    val groupOrder = remember(grouped) {
        grouped.keys.sortedWith(compareByDescending<String> { grouped[it]?.size ?: 0 }.thenBy { it })
    }
    if (richest != null) {
        val top = richest
        GraphBlock(
            title = "$ladder · 体系阶梯",
            sub = "${top.name} · 共 ${top.tiers.size} 级",
            tone = tone,
            onClickSub = { onOpen(top) },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                top.tiers.forEachIndexed { i, t ->
                    if (i > 0) {
                        Text("→", color = tone.strong, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(tone.soft.copy(alpha = 0.55f))
                            .clickable { onOpen(top) }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    ) {
                        Text(t.level, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = tone.strong, maxLines = 1)
                        if (t.name.isNotBlank()) {
                            Text(t.name, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
    groupOrder.forEach { g ->
        val list = grouped[g].orEmpty()
        GraphBlock(title = g, sub = "${list.size} 条", tone = tone, onClickSub = null) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                list.forEach { e -> GraphNode(e, codex, index, tone, hero, onOpen) }
            }
        }
    }
}

@Composable
private fun GraphBlock(
    title: String,
    sub: String,
    tone: ArchiveTone,
    onClickSub: (() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f))
            .padding(11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(tone.strong),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Black,
                color = tone.strong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (onClickSub != null) "$sub ›" else sub,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .then(if (onClickSub != null) Modifier.clickable { onClickSub() } else Modifier)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.height(7.dp))
        content()
    }
}

@Composable
private fun GraphNode(
    e: CodexEntry,
    codex: BookCodex,
    index: Map<String, CodexEntry>,
    tone: ArchiveTone,
    hero: String,
    onOpen: (CodexEntry) -> Unit,
) {
    val ladder = codex.system.ladder.ifBlank { CodexPresets.defaultLadder(codex.system.type) }
    val topTier = e.tiers.lastOrNull()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .clickable { onOpen(e) }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = e.name,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (e.category.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = e.category,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = tone.strong,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(tone.soft)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
        val meta = buildList {
            if (topTier != null) {
                add("$ladder ${topTier.level}" + if (topTier.name.isNotBlank()) "·${topTier.name}" else "")
            }
            if (e.ceiling.isNotBlank()) add("上限 ${e.ceiling.take(14)}")
            if (e.abilities.isNotEmpty()) add("能力 ${e.abilities.size}")
            if (e.people.isNotEmpty()) {
                add(e.people.sortedBy { if (it.who == hero) 0 else 1 }.take(2).joinToString("、") { it.who })
            }
        }.joinToString(" · ")
        if (meta.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = meta,
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (e.relations.isNotEmpty()) {
            Spacer(Modifier.height(5.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                e.relations.take(6).forEach { r ->
                    val target = index[normName(r.target)]
                    Text(
                        text = r.type + " → " + r.target,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (target != null) tone.strong else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(tone.soft.copy(alpha = if (target != null) 0.75f else 0.35f))
                            .then(if (target != null) Modifier.clickable { onOpen(target) } else Modifier)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

/** 词条详情：底部玻璃大窗（能力 / 阶梯 / 上限 / 条件 / 题材字段 / 关系 / 人物 / 出现章节）。 */
@Composable
internal fun CodexEntryOverlay(
    entry: CodexEntry,
    codex: BookCodex?,
    tone: ArchiveTone,
    onClose: () -> Unit,
    onJumpChapter: (Int) -> Unit,
    onOpenEntry: ((CodexEntry) -> Unit)? = null,
    onOpenPerson: ((String) -> Unit)? = null,
) {
    val unit = codex?.shelfOf(entry.shelf)?.unit.orEmpty().ifBlank { CodexPresets.shelfUnit(entry.shelf) }
    val ladder = codex?.system?.ladder.orEmpty().ifBlank { "阶梯" }
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val soft = Color.White.copy(alpha = 0.62f)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB30A0812))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClose() },
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .clip(shape)
                .background(Brush.verticalGradient(listOf(Color(0xF2272238), Color(0xF2120F1A))))
                .border(1.dp, tone.strong.copy(alpha = 0.5f), shape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .padding(horizontal = 16.dp)
                .padding(top = 14.dp, bottom = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = unit + (if (entry.group.isNotBlank()) " · ${entry.group}" else ""),
                        color = tone.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = entry.name,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.category.isNotBlank() || entry.aliases.isNotEmpty()) {
                        Text(
                            text = buildString {
                                if (entry.category.isNotBlank()) append(entry.category)
                                if (entry.aliases.isNotEmpty()) {
                                    if (isNotEmpty()) append(" · ")
                                    append("又名 ").append(entry.aliases.joinToString("、"))
                                }
                            },
                            color = soft,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f))
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✕", color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (entry.summary.isNotBlank()) {
                    Text(
                        text = entry.summary,
                        color = Color.White.copy(alpha = 0.86f),
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                    )
                }
                if (entry.abilities.isNotEmpty()) {
                    OverlayBlock("能力 · ${entry.abilities.size}") {
                        entry.abilities.forEach { ab ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                            ) {
                                Text(ab.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                if (ab.effect.isNotBlank()) {
                                    Text(ab.effect, color = Color.White.copy(alpha = 0.82f), fontSize = 11.5.sp, lineHeight = 17.sp)
                                }
                                if (ab.cost.isNotBlank()) {
                                    Text("代价/限制：${ab.cost}", color = tone.accent, fontSize = 11.sp, lineHeight = 16.sp)
                                }
                            }
                        }
                    }
                }
                if (entry.tiers.isNotEmpty()) {
                    OverlayBlock("$ladder · 共 ${entry.tiers.size} 级") {
                        entry.tiers.forEach { t ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 5.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = t.level,
                                    color = tone.accent,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .width(64.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.08f))
                                        .padding(horizontal = 6.dp, vertical = 3.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    if (t.name.isNotBlank()) {
                                        Text(t.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                    if (t.effect.isNotBlank()) {
                                        Text(t.effect, color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp, lineHeight = 16.sp)
                                    }
                                }
                            }
                        }
                    }
                }
                if (entry.ceiling.isNotBlank() || entry.requirement.isNotBlank()) {
                    OverlayBlock("修炼上限 · 条件") {
                        if (entry.ceiling.isNotBlank()) OverlayLine("能到哪一步", entry.ceiling)
                        if (entry.requirement.isNotBlank()) OverlayLine("条件/代价", entry.requirement)
                    }
                }
                if (entry.extras.isNotEmpty()) {
                    OverlayBlock("补充设定") {
                        entry.extras.forEach { x -> OverlayLine(x.label, x.value) }
                    }
                }
                if (entry.relations.isNotEmpty()) {
                    OverlayBlock("关系 · ${entry.relations.size}") {
                        entry.relations.forEach { r ->
                            val target = if (onOpenEntry != null) {
                                codex?.entries?.firstOrNull { e2 ->
                                    normName(e2.name) == normName(r.target) ||
                                        e2.aliases.any { normName(it) == normName(r.target) }
                                }
                            } else null
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 5.dp)
                                    .then(
                                        if (target != null && onOpenEntry != null) {
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { onOpenEntry(target) }
                                        } else Modifier
                                    ),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = r.type,
                                    color = tone.accent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.08f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = if (target != null) "${r.target}  ›" else r.target,
                                        color = if (target != null) tone.accent else Color.White,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    if (r.note.isNotBlank()) {
                                        Text(r.note, color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp, lineHeight = 15.sp)
                                    }
                                }
                            }
                        }
                    }
                }
                if (entry.people.isNotEmpty()) {
                    OverlayBlock("修习 / 持有 · ${entry.people.size}") {
                        entry.people.forEach { p ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 4.dp)
                                    .then(
                                        if (onOpenPerson != null) {
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { onOpenPerson(p.who) }
                                        } else Modifier
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(p.who, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = buildString {
                                        append(p.role)
                                        if (p.level.isNotBlank()) append(" · ").append(p.level)
                                        if (p.chapter > 0) append(" · 第").append(p.chapter).append("章")
                                    },
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                if (onOpenPerson != null) {
                                    Text("›", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
                                }
                            }
                        }
                    }
                }
                if (entry.chapters.isNotEmpty()) {
                    OverlayBlock("出现章节 · 点章号跳转") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            entry.chapters.take(40).forEach { ch ->
                                Text(
                                    text = "第${ch}章",
                                    color = Color.White.copy(alpha = 0.9f),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(99.dp))
                                        .background(Color.White.copy(alpha = 0.10f))
                                        .clickable { onJumpChapter(ch) }
                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
                if (entry.summary.isBlank() && entry.abilities.isEmpty() && entry.tiers.isEmpty() &&
                    entry.ceiling.isBlank() && entry.requirement.isBlank() && entry.extras.isEmpty() &&
                    entry.relations.isEmpty()
                ) {
                    Text(
                        text = "原文还没有细写这个词条的设定——可以稍后再点「补全到最新」，等 AI 补全后再看。",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }
}

@Composable
private fun OverlayBlock(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    ) {
        Text(
            text = title,
            color = Color.White.copy(alpha = 0.55f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(5.dp))
        content()
    }
}

@Composable
private fun OverlayLine(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.55f),
            fontSize = 11.sp,
            modifier = Modifier.width(72.dp),
        )
        Text(
            text = value,
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f),
        )
    }
}
