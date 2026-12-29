package io.legado.app.ui.book.read.sheet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
 */
@Composable
fun ParagraphCommentSheet(
    show: Boolean,
    book: Book,
    chapterIndex: Int,
    paragraphIndex: Int,
    onDismissRequest: () -> Unit,
) {
    var loading by remember { mutableStateOf(false) }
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
        when {
            loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        Spacer(Modifier.height(12.dp))
                        AppText(
                            text = "正在获取本段本章说…",
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            result == null || !result!!.ok -> {
                val data = result
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val quote = data?.paragraphs?.getOrNull(paragraphIndex - 1).orEmpty()
                    if (quote.isNotBlank()) {
                        AppText(
                            text = "“${quote.take(120)}”",
                            style = LegadoTheme.typography.bodySmall,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    AppText(
                        text = data?.message?.ifBlank { null } ?: "该段暂无书友评论",
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    SmallTonalButton(
                        onClick = { retry++ },
                        text = "重试",
                    )
                }
            }

            else -> {
                val data = result!!
                val comments = data.groups.firstOrNull()?.comments.orEmpty()
                val quote = data.paragraphs.getOrNull(paragraphIndex - 1).orEmpty()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 20.dp),
                ) {
                    AppText(
                        text = buildString {
                            append("起点 · 本段 ")
                            append(data.total)
                            append(" 条书友评论")
                            if (data.localBook) append(" · 已匹配起点同名书")
                        },
                        style = LegadoTheme.typography.labelMedium,
                        color = LegadoTheme.colorScheme.primary,
                    )
                    if (quote.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        AppText(
                            text = "原文：${quote.take(120)}",
                            style = LegadoTheme.typography.bodySmall,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 520.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(comments.size, key = { idx -> comments[idx].id.ifBlank { "c$idx" } }) { idx ->
                            val c = comments[idx]
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AppText(
                                        text = c.nickName,
                                        style = LegadoTheme.typography.labelMedium,
                                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                                    )
                                    AppText(
                                        text = buildString {
                                            if (c.likeCount > 0) {
                                                append("赞 ")
                                                append(c.likeCount)
                                            }
                                            if (c.time.isNotBlank()) {
                                                if (isNotEmpty()) append(" · ")
                                                append(c.time)
                                            }
                                        },
                                        style = LegadoTheme.typography.labelSmall,
                                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                AppText(
                                    text = c.content,
                                    style = LegadoTheme.typography.bodyMedium,
                                )
                                if (c.quoteContent.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    AppText(
                                        text = "回复：${c.quoteContent}",
                                        style = LegadoTheme.typography.bodySmall,
                                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
