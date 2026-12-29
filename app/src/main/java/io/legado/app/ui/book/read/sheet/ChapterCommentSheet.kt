package io.legado.app.ui.book.read.sheet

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.help.book.BookHelp
import io.legado.app.model.chaptercomment.ChapterCommentRepository
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.button.series.SmallTonalButton
import io.legado.app.ui.widget.components.modalBottomSheet.AppModalBottomSheet
import io.legado.app.ui.widget.components.text.AppText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 本章说面板：展示当前章节的章评 / 段评。
 *
 * 在线书直接按书源站点读取；本地同名书按书名 + 作者匹配起点作品，按章节名对齐章节、
 * 按段落序号对齐段评，并把正版章节里的插图一并取回展示。
 */
@Composable
fun ChapterCommentSheet(
    show: Boolean,
    book: Book,
    chapterIndex: Int,
    onDismissRequest: () -> Unit,
) {
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ChapterCommentRepository.Result?>(null) }
    var paragraphs by remember { mutableStateOf<List<String>>(emptyList()) }
    var retry by remember { mutableIntStateOf(0) }

    LaunchedEffect(show, book.bookUrl, chapterIndex, retry) {
        if (!show) return@LaunchedEffect
        loading = true
        result = null
        val loaded = withContext(Dispatchers.IO) {
            val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, chapterIndex)
            if (chapter == null) {
                null to emptyList<String>()
            } else {
                val content = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
                ChapterCommentRepository.load(book, chapter, content) to
                    ChapterCommentRepository.splitParagraphs(content)
            }
        }
        result = loaded.first
        paragraphs = loaded.second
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
                        .height(220.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        Spacer(Modifier.height(12.dp))
                        AppText(
                            text = "正在获取本章说…",
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            result == null || !result!!.ok -> {
                val msg = result?.message?.ifBlank { null } ?: "本章暂无本章说"
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AppText(
                        text = msg,
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    val data = result
                    if (data != null && (data.images.isNotEmpty() || data.groups.isNotEmpty())) {
                        CommentContentBody(data = data, paragraphs = paragraphs)
                    } else {
                        SmallTonalButton(
                            onClick = { retry++ },
                            text = "重试",
                        )
                    }
                }
            }

            else -> {
                CommentContentBody(data = result!!, paragraphs = paragraphs)
            }
        }
    }
}

@Composable
private fun CommentContentBody(
    data: ChapterCommentRepository.Result,
    paragraphs: List<String>,
) {
    val rows = remember(data) {
        buildList<Any> {
            add(HeaderRow(data))
            if (data.images.isNotEmpty()) add(ImageRow(data.images))
            data.groups.forEach { group ->
                add(GroupHeader(group.paragraphIndex, group.count))
                val quote = quoteFor(group.paragraphIndex, paragraphs)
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
            .heightIn(max = 600.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(rows.size, key = { idx -> rows[idx].let { r -> "${r.javaClass.simpleName}_$idx" } }) { idx ->
            when (val row = rows[idx]) {
                is HeaderRow -> {
                    AppText(
                        text = buildString {
                            append(row.data.site)
                            append(" · 共 ")
                            append(row.data.total)
                            append(" 条")
                            if (row.data.localBook) append(" · 已匹配起点同名书")
                        },
                        style = LegadoTheme.typography.labelMedium,
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }

                is ImageRow -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AppText(
                            text = "本章插图（来自正版章节）",
                            style = LegadoTheme.typography.labelMedium,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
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
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                            }
                        }
                    }
                }

                is GroupHeader -> {
                    AppText(
                        text = if (row.paragraphIndex == -1) {
                            "章评 · ${row.count} 条"
                        } else {
                            "段落 ${row.paragraphIndex} · ${row.count} 条"
                        },
                        style = LegadoTheme.typography.titleSmall,
                        color = LegadoTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                is QuoteRow -> {
                    AppText(
                        text = row.quote,
                        style = LegadoTheme.typography.bodySmall,
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }

                is CommentRow -> {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppText(
                                text = row.item.nickName,
                                style = LegadoTheme.typography.labelMedium,
                                color = LegadoTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (row.item.likeCount > 0 || row.item.time.isNotBlank()) {
                                AppText(
                                    text = buildString {
                                        if (row.item.likeCount > 0) append("赞 ${row.item.likeCount}")
                                        if (row.item.likeCount > 0 && row.item.time.isNotBlank()) append(" · ")
                                        if (row.item.time.isNotBlank()) append(row.item.time)
                                    },
                                    style = LegadoTheme.typography.labelSmall,
                                    color = LegadoTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        AppText(
                            text = row.item.content,
                            style = LegadoTheme.typography.bodyMedium,
                        )
                        if (row.item.quoteContent.isNotBlank()) {
                            AppText(
                                text = "回复：${row.item.quoteContent}",
                                style = LegadoTheme.typography.labelSmall,
                                color = LegadoTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                            )
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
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
