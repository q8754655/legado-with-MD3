package io.legado.app.ui.main.bookshelf

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.help.book.isLocal
import java.io.File

/**
 * 书架长按操作面板 v2：
 * - 顶部书卡头（封面 / 书名+置顶标 / 作者·来源 / 阅读进度）；
 * - 快捷四键：置顶、听书、详情、分享；
 * - 「移至分组」「移除书架」在同一面板内切换二级页（分组支持搜索、2 列彩色卡片；移除按本地/网络书区分确认）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookActionSheet(
    book: Book?,
    onDismiss: () -> Unit,
    onTogglePin: (Book) -> Unit,
    onReadAloud: (Book) -> Unit,
    onRemoveFromShelf: (Book, deleteOriginal: Boolean) -> Unit,
    onOpenInfo: (Book) -> Unit,
    groups: List<BookGroup>,
    onPickGroup: (Book, Long) -> Unit,
    onShare: (Book) -> Unit,
) {
    if (book == null) return
    // 0=主菜单 1=选分组 2=移除确认；按书切换时重置
    var page by remember(book.bookUrl) { mutableStateOf(0) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 22.dp)) {
            when (page) {
                1 -> GroupPickerPage(
                    groups = groups,
                    currentGroupId = book.group,
                    onPick = { groupId ->
                        onPickGroup(book, groupId)
                        onDismiss()
                    },
                    onCancel = { page = 0 },
                )

                2 -> RemoveConfirmPage(
                    book = book,
                    onConfirm = { deleteOriginal ->
                        onRemoveFromShelf(book, deleteOriginal)
                        onDismiss()
                    },
                    onCancel = { page = 0 },
                )

                else -> {
                    SheetHeaderCard(
                        book = book,
                        onClick = {
                            onOpenInfo(book)
                            onDismiss()
                        },
                    )
                    Spacer(Modifier.height(12.dp))

                    // 快捷四键
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QuickKey(
                            label = if (book.isPinned) "取消置顶" else "置顶",
                            active = book.isPinned,
                            modifier = Modifier.weight(1f),
                        ) {
                            onTogglePin(book)
                            onDismiss()
                        }
                        QuickKey("听书", modifier = Modifier.weight(1f)) {
                            onReadAloud(book)
                            onDismiss()
                        }
                        QuickKey("详情", modifier = Modifier.weight(1f)) {
                            onOpenInfo(book)
                            onDismiss()
                        }
                        QuickKey("分享", modifier = Modifier.weight(1f)) {
                            onShare(book)
                            onDismiss()
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            MenuRow("移至分组", trailing = "›") { page = 1 }
                            Box(
                                Modifier.fillMaxWidth().height(1.dp)
                                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            )
                            MenuRow("移除书架", trailing = "›", danger = true) { page = 2 }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetHeaderCard(book: Book, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val cover = book.getDisplayCover().orEmpty()
            val isLocal = book.isLocal
            val format = book.originName.substringAfterLast('.', '').uppercase()
            Box(
                Modifier.size(50.dp, 68.dp).clip(RoundedCornerShape(9.dp))
                    .background(
                        Brush.linearGradient(
                            if (isLocal) listOf(Color(0xFF0F766E), Color(0xFF34D399))
                            else listOf(Color(0xFF6B4EFF), Color(0xFFB49BFF))
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(book.name.take(1), color = Color.White, fontWeight = FontWeight.Black, fontSize = 22.sp)
                if (cover.isNotBlank()) {
                    val model: Any = if (book.isLocal) File(cover) else cover
                    AsyncImage(
                        model = model,
                        contentDescription = book.name,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        book.name,
                        fontWeight = FontWeight.Black,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isLocal) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "本地" + if (format.isNotBlank()) " · $format" else "",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF0F766E),
                            modifier = Modifier.clip(RoundedCornerShape(5.dp))
                                .background(Color(0xFFE6F7F4)).padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    if (book.isPinned) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "置顶",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFB42318),
                            modifier = Modifier.clip(RoundedCornerShape(5.dp))
                                .background(Color(0xFFFFF1EF)).padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    listOf(
                        book.author.ifBlank { "佚名" },
                        if (isLocal) "本地 · ${format.ifBlank { "书籍" }}" else book.originName.ifBlank { book.origin }
                    ).filter { it.isNotBlank() }.joinToString(" · "),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(7.dp))
                val total = book.totalChapterNum.coerceAtLeast(1)
                val current = (book.durChapterIndex + 1).coerceIn(0, total)
                val percent = if (total > 0) current.toFloat() / total else 0f
                LinearProgressIndicator(
                    progress = { percent.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = Color(0xFF6B4EFF),
                    trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (!book.durChapterTitle.isNullOrBlank()) {
                        "第 ${book.durChapterIndex + 1} 章 · ${(percent * 100).toInt()}% · ${book.durChapterTitle.orEmpty()}"
                    } else {
                        "尚未开始阅读"
                    },
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QuickKey(
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = if (active) Color(0xFFFFF1EF) else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (active) androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFF5C2BC)) else null,
    ) {
        Text(
            label,
            modifier = Modifier.padding(vertical = 10.dp),
            textAlign = TextAlign.Center,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) Color(0xFFB42318) else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun MenuRow(
    label: String,
    trailing: String = "",
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        if (trailing.isNotBlank()) {
            Text(trailing, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val groupColors = listOf(
    Color(0xFFB42318), Color(0xFFE86A17), Color(0xFFC0267C), Color(0xFF4B5BD6),
    Color(0xFF0F8A6A), Color(0xFF8C5A2B), Color(0xFF5F6B7A), Color(0xFF7A3FB8),
)

private fun groupColor(name: String): Color =
    groupColors[(name.hashCode() and 0x7fffffff) % groupColors.size]

@Composable
private fun GroupPickerPage(
    groups: List<BookGroup>,
    currentGroupId: Long,
    onPick: (Long) -> Unit,
    onCancel: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(groups, query) {
        if (query.isBlank()) groups
        else groups.filter { it.groupName.contains(query, ignoreCase = true) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("移至分组", fontSize = 17.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
        TextButton(onClick = onCancel) { Text("返回") }
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            if (query.isBlank()) {
                Text("搜索分组…", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
            }
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    if (filtered.isEmpty()) {
        Text(
            text = if (groups.isEmpty()) "还没有自定义分组，先在书架「分组管理」里新建一个吧" else "没有匹配的分组",
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 22.dp),
        )
    } else {
        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
            items((filtered.size + 1) / 2) { rowIdx ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (col in 0..1) {
                        val g = filtered.getOrNull(rowIdx * 2 + col)
                        if (g == null) {
                            Spacer(Modifier.weight(1f))
                        } else {
                            val selected = g.groupId == currentGroupId
                            val color = groupColor(g.groupName)
                            Surface(
                                onClick = { onPick(g.groupId) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) color.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surfaceContainerLow,
                                border = if (selected) androidx.compose.foundation.BorderStroke(1.2.dp, color.copy(alpha = 0.55f)) else null,
                            ) {
                                Row(Modifier.padding(horizontal = 10.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(9.dp).clip(CircleShape).background(color))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        g.groupName.ifBlank { "分组 ${g.groupId}" },
                                        fontSize = 12.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (selected) {
                                        Text("✓", color = color, fontWeight = FontWeight.Black, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoveConfirmPage(
    book: Book,
    onConfirm: (deleteOriginal: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val local = book.isLocal
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("移除《${book.name}》", fontSize = 17.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
        TextButton(onClick = onCancel) { Text("返回") }
    }
    Text(
        text = if (local) {
            "移出书架会同时删除这本书的阅读进度与书签。原文件如何处理？"
        } else {
            "移出书架会同时删除这本书的阅读进度、书签与缓存。确定移除吗？"
        },
        fontSize = 12.5.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        lineHeight = 18.sp,
    )
    if (local) {
        Surface(
            onClick = { onConfirm(false) },
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        ) {
            Text(
                "仅移出书架（保留原文件）",
                modifier = Modifier.padding(vertical = 12.dp),
                textAlign = TextAlign.Center,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFB42318),
            )
        }
        Surface(
            onClick = { onConfirm(true) },
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFFFDECEC),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                "移出并删除原文件",
                modifier = Modifier.padding(vertical = 12.dp),
                textAlign = TextAlign.Center,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF9B1C1C),
            )
        }
    } else {
        Surface(
            onClick = { onConfirm(false) },
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFFFDECEC),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                "移除书架",
                modifier = Modifier.padding(vertical = 12.dp),
                textAlign = TextAlign.Center,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF9B1C1C),
            )
        }
    }
}
