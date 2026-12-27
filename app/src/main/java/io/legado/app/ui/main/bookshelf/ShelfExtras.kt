package io.legado.app.ui.main.bookshelf

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import io.legado.app.help.book.isLocal
import io.legado.app.ui.widget.components.reorderAccessibility
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.io.File

/** 频道配色：起点红金 / 番茄橙 / 刺猬猫紫粉 / 飞卢黑金 / 非起点蓝灰 */
private fun channelColors(name: String): Pair<Color, Color> = when {
    // 「非起点」必须放在「起点」前面判断，否则 contains("起点") 会把非起点也染成起点红
    name.contains("非起点") -> Color(0xFF4B5563) to Color(0xFFF1F3F6)
    name.contains("起点") -> Color(0xFFB42318) to Color(0xFFFFF1EF)
    name.contains("番茄") -> Color(0xFFE86A17) to Color(0xFFFFF3E8)
    name.contains("刺猬猫") -> Color(0xFFC0267C) to Color(0xFFFCEBF4)
    name.contains("飞卢") -> Color(0xFF1D2433) to Color(0xFFEEF0F5)
    else -> Color(0xFF3B5BDB) to Color(0xFFEDF1FF)
}

/** 从书架书籍里挑出最近在读的一本（阅读进度时间最新且已开始阅读） */
internal fun pickContinueBook(items: List<BookUiItem>): BookShelfItem? {
    return items.asSequence()
        .map { it.book }
        .filter { it.durChapterTime > 0L && !it.durChapterTitle.isNullOrBlank() }
        .maxByOrNull { it.durChapterTime }
}

/**
 * 书架频道彩色胶囊条。
 * 选中为实心平台主色，未选中为浅底同色字；最右为管理入口。
 * 频道胶囊支持长按拖动调整顺序（[pinnedLeading]，通常是「全部」，固定最左不参与排序），
 * 松手后通过 [onReorder] 回传完整频道名顺序。
 */
@Composable
internal fun ShelfChannelBar(
    channels: List<String>,
    selected: String?,
    counts: Map<String, Int>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    pinnedLeading: String? = null,
    onReorder: ((List<String>) -> Unit)? = null,
) {
    val hapticFeedback = LocalHapticFeedback.current
    val displayState = remember(channels) { mutableStateOf(channels) }
    LaunchedEffect(channels) {
        displayState.value = channels
    }
    val listState = rememberLazyListState()
    val pinCount = if (pinnedLeading != null && channels.firstOrNull() == pinnedLeading) 1 else 0
    var dragged by remember { mutableStateOf(false) }
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        if (onReorder == null) return@rememberReorderableLazyListState
        val cur = displayState.value
        val fromIndex = from.index.coerceAtLeast(pinCount)
        val toIndex = to.index.coerceAtLeast(pinCount)
        if (fromIndex in cur.indices && toIndex in cur.indices && fromIndex != toIndex) {
            dragged = true
            displayState.value = cur.toMutableList().apply {
                add(toIndex, removeAt(fromIndex))
            }
        }
    }
    LaunchedEffect(reorderableState.isAnyItemDragging) {
        if (!reorderableState.isAnyItemDragging && dragged) {
            dragged = false
            val ordered = displayState.value
            // 被钉住的「全部」始终放在最前
            val normalized = if (pinnedLeading != null && ordered.firstOrNull() != pinnedLeading) {
                listOf(pinnedLeading) + ordered.filter { it != pinnedLeading }
            } else ordered
            displayState.value = normalized
            onReorder?.invoke(normalized)
        }
    }

    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(displayState.value, key = { _, name -> name }) { index, name ->
            ReorderableItem(state = reorderableState, key = name) { isDragging ->
                val (accent, soft) = channelColors(name)
                val isSelected = name == selected
                val count = counts[name]
                val pinned = index < pinCount || onReorder == null
                val dragModifier = if (pinned) {
                    Modifier
                } else {
                    Modifier
                        .zIndex(if (isDragging) 1f else 0f)
                        .reorderAccessibility(
                            index = index - pinCount,
                            itemCount = (displayState.value.size - pinCount).coerceAtLeast(1),
                        ) { from, to ->
                            val cur = displayState.value
                            val fromIndex = (from + pinCount).coerceIn(pinCount, cur.lastIndex)
                            val toIndex = (to + pinCount).coerceIn(pinCount, cur.lastIndex)
                            if (fromIndex != toIndex) {
                                val reordered = cur.toMutableList().apply {
                                    add(toIndex, removeAt(fromIndex))
                                }
                                displayState.value = reordered
                                onReorder?.invoke(
                                    if (pinnedLeading != null && reordered.firstOrNull() != pinnedLeading) {
                                        listOf(pinnedLeading) + reordered.filter { it != pinnedLeading }
                                    } else reordered
                                )
                            }
                        }
                        .longPressDraggableHandle(
                            onDragStarted = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            },
                            onDragStopped = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
                            },
                        )
                }
                Surface(
                    onClick = { onSelect(name) },
                    shape = RoundedCornerShape(999.dp),
                    color = if (isSelected) accent else soft,
                    tonalElevation = 0.dp,
                    shadowElevation = if (isDragging) 5.dp else 0.dp,
                    modifier = dragModifier,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = name,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isSelected) Color.White else accent,
                            maxLines = 1,
                        )
                        if (count != null && count > 0) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = count.toString(),
                                fontSize = 10.5.sp,
                                color = if (isSelected) Color.White.copy(alpha = 0.85f) else accent.copy(alpha = 0.75f),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        if (trailing != null) {
            item(key = "channel_trailing") { trailing() }
        }
    }
}

/**
 * 书架顶部「继续阅读」卡：最近在读的一本书，点卡片直接打开阅读，长按沿用书架长按面板。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShelfContinueCard(
    book: BookShelfItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cover = book.getDisplayCover().orEmpty()
    val total = book.totalChapterNum.coerceAtLeast(1)
    val current = (book.durChapterIndex + 1).coerceIn(0, total)
    val percent = if (book.totalChapterNum > 0) current.toFloat() / total else 0f
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp, 58.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF6B4EFF), Color(0xFFB49BFF)))),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = book.name.take(1),
                    color = Color.White,
                    fontWeight = FontWeight.Black,
                    fontSize = 20.sp,
                )
                if (cover.isNotBlank()) {
                    val model: Any = if (book.isLocal) File(cover) else cover
                    AsyncImage(
                        model = model,
                        contentDescription = book.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "继续阅读",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = book.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = buildString {
                        if (!book.durChapterTitle.isNullOrBlank()) {
                            append("第 ${book.durChapterIndex + 1} 章 · ")
                        }
                        append("${(percent * 100).toInt()}%")
                        if (!book.durChapterTitle.isNullOrBlank()) {
                            append(" · ${book.durChapterTitle}")
                        }
                    },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { percent.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )
            }
            Spacer(Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "继续阅读",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/** 继续阅读卡片高度（用于从列表顶部内边距中扣除，避免重复留白） */
internal val ShelfContinueCardHeight = 84.dp
