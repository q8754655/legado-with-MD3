package io.legado.app.ui.book.read

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.legado.app.domain.model.BookCodex
import io.legado.app.domain.model.CodexEntry
import io.legado.app.domain.model.CodexPresets
import io.legado.app.domain.usecase.GenerateBookCodexUseCase
import io.legado.app.ui.book.archive.ArchiveTone
import io.legado.app.ui.book.archive.CodexChip
import io.legado.app.ui.book.archive.CodexEntryOverlay
import io.legado.app.ui.book.archive.CodexRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/**
 * 阅读页「设定集」随读查询：读取本书已缓存的设定集（藏经阁 / 异能阁 / 灵兽谱 …），
 * 支持搜索 / 按书架筛选 / 点词条看详情（能力·阶梯·上限·关系），出现章节可直接跳章。
 * 不在这里调 AI，整理入口仍在「书籍详情 → 伴读档案」对应页签。
 */
@Composable
internal fun ReaderCodexLookup(
    bookUrl: String,
    onDismiss: () -> Unit,
    onJumpChapter: (Int) -> Unit,
) {
    val useCase: GenerateBookCodexUseCase = koinInject()
    var codex by remember(bookUrl) { mutableStateOf<BookCodex?>(null) }
    var loaded by remember(bookUrl) { mutableStateOf(false) }
    var query by rememberSaveable(bookUrl) { mutableStateOf("") }
    var shelfFilter by rememberSaveable(bookUrl) { mutableStateOf("") }
    var picked by remember(bookUrl) { mutableStateOf<CodexEntry?>(null) }

    LaunchedEffect(bookUrl) {
        codex = withContext(Dispatchers.IO) {
            runCatching { useCase.loadCached(bookUrl) }.getOrNull()
        }
        loaded = true
    }

    val tone = remember { ArchiveTone.of(258) }
    val scrim = remember { MutableInteractionSource() }
    val panel = remember { MutableInteractionSource() }

    Dialog(
        onDismissRequest = { if (picked != null) picked = null else onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // 独立窗口承载：阅读页主窗口里还有正文手势层，同层 Compose 的弹层会收不到点击
        Box(modifier = Modifier.fillMaxSize()) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.42f))
            .clickable(interactionSource = scrim, indication = null) { onDismiss() },
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .background(MaterialTheme.colorScheme.surface)
                .clickable(interactionSource = panel, indication = null) {}
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = codex?.mainShelfName?.ifBlank { "藏经阁" } ?: "藏经阁",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Black,
                        color = tone.strong,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val sub = if (codex != null) {
                        val c = codex!!
                        "${CodexPresets.typeLabel(c.system.type)}体系 · ${c.entries.size} 条词条 · 已整理至第 ${c.analyzedTo} 章"
                    } else {
                        "本书的功法 / 异能 / 法术 / 灵兽 / 副本等设定，随读随查"
                    }
                    Text(
                        text = sub,
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.size(8.dp))
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✕", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(8.dp))
            val cx = codex
            if (cx == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (!loaded) {
                            "正在读取设定集…"
                        } else {
                            "这本书还没有整理过设定集。\n到「书籍详情 → 伴读档案 → 藏经阁」点「开始整理」，之后回来就能随读随查。"
                        },
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                val shelves = cx.shelvesWithEntries().ifEmpty { cx.shelves }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CodexChip(
                        label = "全部 ${cx.entries.size}",
                        selected = shelfFilter.isBlank(),
                        tone = tone,
                        onClick = { shelfFilter = "" },
                    )
                    shelves.forEach { s ->
                        CodexChip(
                            label = "${s.name} ${cx.entries.count { it.shelf == s.id }}",
                            selected = shelfFilter == s.id,
                            tone = tone,
                            onClick = { shelfFilter = if (shelfFilter == s.id) "" else s.id },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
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
                                    text = "查词条：功法 / 人物 / 能力 / 副本…",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                    fontSize = 12.5.sp,
                                )
                            }
                            inner()
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
                val q = query.trim()
                val filtered = cx.entries.filter { e ->
                    (shelfFilter.isBlank() || e.shelf == shelfFilter) &&
                        (q.isEmpty() || e.name.contains(q, true) || e.aliases.any { it.contains(q, true) } ||
                            e.category.contains(q, true) || e.summary.contains(q, true) ||
                            e.abilities.any { it.name.contains(q, true) || it.effect.contains(q, true) } ||
                            e.people.any { it.who.contains(q, true) })
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (filtered.isEmpty()) {
                        Text(
                            text = "没有找到相关词条",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        filtered.forEach { e ->
                            CodexRow(e, cx, "", tone) { picked = e }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }

    val sel = picked
    if (sel != null) {
        CodexEntryOverlay(
            entry = sel,
            codex = codex,
            tone = tone,
            onClose = { picked = null },
            onJumpChapter = { ch ->
                picked = null
                onJumpChapter(ch)
            },
            onOpenEntry = { picked = it },
            onOpenPerson = null,
        )
    }
        }
    }
}
