package io.legado.app.ui.book.read.sheet

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.legado.app.data.entities.Book
import io.legado.app.model.chaptercomment.ChapterCommentRepository
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.button.series.SmallTonalButton
import io.legado.app.ui.widget.components.modalBottomSheet.AppModalBottomSheet
import io.legado.app.ui.widget.components.text.AppText

/**
 * 本章说面板（更多操作 → 本章说）：展示当前章节的章评 / 段评。
 *
 * 在线书直接按书源站点读取；本地同名书按书名 + 作者匹配起点 / 番茄 / 七猫 / 书旗同名作品，
 * 按章节名对齐章节、按段落序号 / 段落文本对齐段评。
 */
@Composable
fun ChapterCommentSheet(
    show: Boolean,
    book: Book,
    chapterIndex: Int,
    onDismissRequest: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var result by remember { mutableStateOf<ChapterCommentRepository.Result?>(null) }
    var retry by remember { mutableIntStateOf(0) }

    LaunchedEffect(show, book.bookUrl, chapterIndex, retry) {
        if (!show) return@LaunchedEffect
        loading = true
        result = null
        result = ChapterCommentRepository.loadAt(book, chapterIndex)
        loading = false
    }

    AppModalBottomSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        title = "本章说",
    ) {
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
                            text = "正在获取本章说…",
                            style = LegadoTheme.typography.bodySmall,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            result == null || !result!!.ok -> {
                val msg = result?.message?.ifBlank { null } ?: "本章暂无本章说"
                val data = result
                if (data != null && (data.images.isNotEmpty() || data.groups.isNotEmpty())) {
                    CommentContentBody(data = data)
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(commentSheetBodyHeight()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        AppText(
                            text = msg,
                            style = LegadoTheme.typography.bodyMedium,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        SmallTonalButton(
                            onClick = { retry++ },
                            text = "重试",
                        )
                    }
                }
            }

            else -> {
                CommentContentBody(data = result!!)
            }
        }
    }
}

@Composable
private fun CommentContentBody(data: ChapterCommentRepository.Result) {
    val rows = remember(data) {
        buildList<Any> {
            add(HeaderRow(data))
            if (data.images.isNotEmpty()) add(ImageRow(data.images))
            data.groups.forEach { group ->
                add(GroupHeader(group.paragraphIndex, group.count))
                val quote = quoteFor(group.paragraphIndex, data.paragraphs)
                if (quote.isNotBlank()) add(QuoteRow(group.paragraphIndex, quote))
                group.comments.forEach { c ->
                    add(CommentRow(c))
                }
            }
        }
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .height(commentSheetBodyHeight()),
        verticalArrangement = Arrangement.Top,
    ) {
        items(rows.size, key = { idx -> rows[idx].let { r -> "${r.javaClass.simpleName}_$idx" } }) { idx ->
            when (val row = rows[idx]) {
                is HeaderRow -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CommentTag(row.data.site.ifBlank { "起点" })
                        Spacer(Modifier.width(8.dp))
                        AppText(
                            text = "共 ${row.data.total} 条",
                            style = LegadoTheme.typography.labelMedium,
                            color = LegadoTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.weight(1f))
                        if (row.data.localBook) {
                            AppText(
                                text = "已匹配${row.data.site.ifBlank { "起点" }}同名书",
                                style = LegadoTheme.typography.labelSmall,
                                color = LegadoTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                is ImageRow -> {
                    Column(
                        modifier = Modifier.padding(bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AppText(
                            text = "书友配图 · 来自本章说",
                            style = LegadoTheme.typography.labelSmall,
                            color = LegadoTheme.colorScheme.primary,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            row.urls.forEach { url ->
                                AsyncImage(
                                    model = url,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(width = 96.dp, height = 132.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(LegadoTheme.colorScheme.surfaceContainerHigh),
                                )
                            }
                        }
                    }
                }

                is GroupHeader -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CommentTag(
                            when (row.paragraphIndex) {
                                -2 -> "全书书评"
                                -1 -> "章评"
                                else -> "段落 ${row.paragraphIndex}"
                            },
                        )
                        Spacer(Modifier.width(8.dp))
                        AppText(
                            text = "${row.count} 条",
                            style = LegadoTheme.typography.labelMedium,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is QuoteRow -> {
                    CommentQuoteCard(
                        text = row.quote,
                        label = "原文",
                        maxLines = 2,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }

                is CommentRow -> {
                    CommentEntry(row.item)
                    if (rows.getOrNull(idx + 1) is CommentRow) CommentDivider()
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

private fun quoteFor(paragraphIndex: Int, paragraphs: List<String>): String {
    if (paragraphIndex <= 0) return ""
    return paragraphs.getOrNull(paragraphIndex - 1).orEmpty().take(120)
}

private data class HeaderRow(val data: ChapterCommentRepository.Result)
private data class ImageRow(val urls: List<String>)
private data class GroupHeader(val paragraphIndex: Int, val count: Int)
private data class QuoteRow(val paragraphIndex: Int, val quote: String)
private data class CommentRow(val item: ChapterCommentRepository.CommentItem)
