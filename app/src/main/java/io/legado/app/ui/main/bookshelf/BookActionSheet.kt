package io.legado.app.ui.main.bookshelf

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.legado.app.data.entities.Book
import io.legado.app.help.book.isLocal

/**
 * 书架长按操作面板（仿起点）：置顶/取消置顶、听书、移至分组、详情、移除书架、分享书名。
 * 二级操作（选分组 / 移除确认）都在同一个面板内切换内容，避免在 ModalBottomSheet 上再叠
 * 一个 Dialog 窗口（部分机型会被底部弹层挡住）。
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
    groups: List<io.legado.app.data.entities.BookGroup>,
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
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                text = book.name,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                textAlign = TextAlign.Center,
            )
            when (page) {
                1 -> GroupPickerPage(
                    groups = groups,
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
                    // 图标网格（5 个操作，自动排 3 列；用文字代替图标，零额外依赖）
                    val actions = listOf(
                        Action(if (book.isPinned) "取消置顶" else "置顶", true) { onTogglePin(book) },
                        Action("听书", true) { onReadAloud(book) },
                        Action("移至分组", false) { page = 1 },
                        Action("详情", true) { onOpenInfo(book) },
                        Action("移除书架", false) { page = 2 },
                    )
                    for (row in actions.chunked(3)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            for (action in row) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 4.dp)
                                        .clickable {
                                            action.onClick()
                                            if (action.dismissAfter) onDismiss()
                                        },
                                ) {
                                    Text(
                                        text = action.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 14.dp),
                                    )
                                }
                            }
                            // 末行不足 3 个时补空位，保证按钮宽度与上一行一致
                            repeat(3 - row.size) {
                                Surface(
                                    color = androidx.compose.ui.graphics.Color.Transparent,
                                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                                ) {}
                            }
                        }
                    }
                    Text(
                        text = "分享书名",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onShare(book); onDismiss() }
                            .padding(vertical = 16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupPickerPage(
    groups: List<io.legado.app.data.entities.BookGroup>,
    onPick: (Long) -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (groups.isEmpty()) {
            Text(
                text = "还没有自定义分组，先在书架「分组管理」里新建一个吧",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                textAlign = TextAlign.Center,
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(groups.size) { idx ->
                    val g = groups[idx]
                    Text(
                        text = g.groupName.ifBlank { "分组 ${g.groupId}" },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(g.groupId) }
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                    )
                }
            }
        }
        TextButton(onClick = onCancel) {
            Text("取消")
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
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = if (local) {
                "移出书架会同时删除这本书的阅读进度与书签。本地文件如何处理？"
            } else {
                "移出书架会同时删除这本书的阅读进度与书签，确定移除《${book.name}》吗？"
            },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        )
        if (local) {
            TextButton(
                onClick = { onConfirm(false) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("仅移出书架（保留原文件）")
            }
            TextButton(
                onClick = { onConfirm(true) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "移出并删除原文件",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        } else {
            TextButton(
                onClick = { onConfirm(false) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("移出书架", color = MaterialTheme.colorScheme.error)
            }
        }
        TextButton(onClick = onCancel) {
            Text("取消")
        }
    }
}

private data class Action(
    val label: String,
    val dismissAfter: Boolean,
    val onClick: () -> Unit,
)
