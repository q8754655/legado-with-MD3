package io.legado.app.ui.main.bookshelf

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.legado.app.data.entities.Book

/**
 * 书架长按操作面板（仿起点）：置顶/取消置顶、听书、移除书架、移至分组、查看详情、分享书名。
 * 本地书专用，不含订阅/更新提醒/下载等网络功能。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookActionSheet(
    book: Book?,
    onDismiss: () -> Unit,
    onTogglePin: (Book) -> Unit,
    onReadAloud: (Book) -> Unit,
    onRemoveFromShelf: (Book) -> Unit,
    onOpenInfo: (Book) -> Unit,
    groups: List<io.legado.app.data.entities.BookGroup>,
    onPickGroup: (Book, Long) -> Unit,
    onShare: (Book) -> Unit,
) {
    if (book == null) return
    var showGroupPicker by remember { mutableStateOf(false) }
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
            // 3x3 图标按钮网格（用文字代替图标，零额外依赖）
            val actions = listOf(
                Action(if (book.isPinned) "取消置顶" else "置顶", true) { onTogglePin(book) },
                Action("听书", true) { onReadAloud(book) },
                Action("移至分组", false) { showGroupPicker = true },
                Action("详情", true) { onOpenInfo(book) },
                Action("移除书架", true) { onRemoveFromShelf(book) },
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

    // 移至分组：本面板内置选择列表，选中即改 book.group，不再跳详情
    if (showGroupPicker) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showGroupPicker = false },
            title = { Text("移至分组") },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(groups.size) { idx ->
                        val g = groups[idx]
                        Text(
                            text = g.groupName.ifBlank { "分组 ${g.groupId}" },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onPickGroup(book, g.groupId)
                                    showGroupPicker = false
                                    onDismiss()
                                }
                                .padding(vertical = 12.dp, horizontal = 4.dp),
                        )
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { showGroupPicker = false }) {
                    Text("取消")
                }
            },
        )
    }
}

private data class Action(
    val label: String,
    val dismissAfter: Boolean,
    val onClick: () -> Unit,
)
