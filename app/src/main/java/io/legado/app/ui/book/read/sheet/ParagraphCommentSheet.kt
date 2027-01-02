package io.legado.app.ui.book.read.sheet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.legado.app.data.entities.Book
import io.legado.app.model.chaptercomment.ChapterCommentRepository
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.button.series.SmallTonalButton
import io.legado.app.ui.widget.components.modalBottomSheet.AppModalBottomSheet
import io.legado.app.ui.widget.components.text.AppText

/**
 * 段落本章说弹窗：点正文段末的评论数气泡后弹出，显示该段原文与书友对这一段的评论。
 * 只读展示（不需要发评），结构：原文引用卡 → 统计行 → 评论列表。
 */
@Composable
fun ParagraphCommentSheet(
    show: Boolean,
    book: Book,
    chapterIndex: Int,
    paragraphIndex: Int,
    onDismissRequest: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var result by remember { mutableStateOf<ChapterCommentRepository.Result?>(null) }
    var retry by remember { mutableIntStateOf(0) }

    LaunchedEffect(show, book.bookUrl, chapterIndex, paragraphIndex, retry) {
        if (!show) return@LaunchedEffect
        loading = true
        result = null
        result = ChapterCommentRepository.loadParagraphAt(book, chapterIndex, paragraphIndex)
        loading = false
    }

    AppModalBottomSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        title = "段落 $paragraphIndex · 本章说",
    ) {
        val data = result
        val quote = data?.paragraphs?.getOrNull(paragraphIndex - 1).orEmpty()
        when {
            loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(commentSheetBodyHeight()),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        Spacer(Modifier.height(12.dp))
                        AppText(
                            text = "正在获取本段本章说…",
                            style = LegadoTheme.typography.bodySmall,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            data == null || !data.ok -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(commentSheetBodyHeight()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (quote.isNotBlank()) {
                        CommentQuoteCard(
                            text = quote,
                            label = "原文 · 第 $paragraphIndex 段",
                        )
                        Spacer(Modifier.height(18.dp))
                    }
                    AppText(
                        text = data?.message?.ifBlank { null } ?: "该段暂无书友评论",
                        style = LegadoTheme.typography.bodyMedium,
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    SmallTonalButton(
                        onClick = { retry++ },
                        text = "重试",
                    )
                }
            }

            else -> {
                val comments = data.groups.firstOrNull()?.comments.orEmpty()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(commentSheetBodyHeight()),
                ) {
                    if (quote.isNotBlank()) {
                        CommentQuoteCard(
                            text = quote,
                            label = "原文 · 第 $paragraphIndex 段",
                        )
                        Spacer(Modifier.height(14.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CommentTag(data.site.ifBlank { "起点" })
                        Spacer(Modifier.width(8.dp))
                        val loadedHint = if (data.loaded > 0 && data.loaded != data.total) {
                            " · 已加载 ${data.loaded} 条"
                        } else ""
                        AppText(
                            text = "本段 ${data.total} 条书友评论$loadedHint",
                            style = LegadoTheme.typography.labelMedium,
                            color = LegadoTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.weight(1f))
                        if (data.localBook) {
                            AppText(
                                text = "已匹配${data.site.ifBlank { "起点" }}同名书",
                                style = LegadoTheme.typography.labelSmall,
                                color = LegadoTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    if (comments.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(
                                text = "这一段还没有书友评论",
                                style = LegadoTheme.typography.bodyMedium,
                                color = LegadoTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            verticalArrangement = Arrangement.Top,
                        ) {
                            items(comments.size, key = { idx -> comments[idx].id.ifBlank { "c$idx" } }) { idx ->
                                CommentEntry(
                                    item = comments[idx],
                                    replyLoader = { reviewId, page ->
                                        ChapterCommentRepository.loadReplies(
                                            book, chapterIndex, reviewId, page, data.site
                                        )
                                    },
                                )
                                if (idx < comments.size - 1) CommentDivider()
                            }
                            item { Spacer(Modifier.height(10.dp)) }
                        }
                    }
                }
            }
        }
    }
}
