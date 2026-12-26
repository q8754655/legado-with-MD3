package io.legado.app.ui.main.bookshelf

import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.legado.app.data.entities.Book
import io.legado.app.help.book.isLocal
import io.legado.app.ui.widget.components.modalBottomSheet.AppModalBottomSheet
import org.koin.androidx.compose.koinViewModel

/** 同一本地文件（按规范化路径合并）对应的重复书架记录。 */
data class LocalDuplicateGroup(
    val normalizedUrl: String,
    val keep: Book,
    val duplicates: List<Book>,
)

private fun normalizeLocalBookUrl(bookUrl: String): String = bookUrl
    .substringBefore('#')
    .trim()
    .replace("/storage/emulated/0/", "/sdcard/")
    .replace("/storage/self/primary/", "/sdcard/")
    .replace(Regex("/+"), "/")

private fun duplicateKeepRank(book: Book): Long {
    val started = book.durChapterIndex > 0 || book.durChapterPos > 0 || !book.durChapterTitle.isNullOrBlank()
    val parsed = if (book.totalChapterNum > 0) 1L else 0L
    val sdcardPath = if (book.bookUrl.startsWith("/sdcard/")) 1L else 0L
    return (if (started) 1L else 0L) * 1_000_000_000L +
        parsed * 10_000_000L +
        book.totalChapterNum.coerceAtLeast(0).toLong() * 1_000L +
        book.durChapterIndex.coerceAtLeast(0) * 10L +
        sdcardPath
}

/** 找出同一本地文件因路径别名（/sdcard 与 /storage/emulated/0）或重复导入产生的多余记录。 */
fun findDuplicateLocalBooks(books: List<Book>): List<LocalDuplicateGroup> {
    val grouped = LinkedHashMap<String, MutableList<Book>>()
    books.forEach { book ->
        if (!book.isLocal) return@forEach
        val key = normalizeLocalBookUrl(book.bookUrl)
        grouped.getOrPut(key) { mutableListOf() }.add(book)
    }
    return grouped.mapNotNull { (key, list) ->
        if (list.size <= 1) return@mapNotNull null
        val sorted = list.sortedWith(
            compareByDescending<Book> { duplicateKeepRank(it) }
                .thenBy { if (it.bookUrl.startsWith("/sdcard/")) 0 else 1 }
        )
        LocalDuplicateGroup(key, sorted.first(), sorted.drop(1))
    }.sortedBy { it.keep.name + it.keep.author }
}

private fun Book.progressLabel(): String {
    val chapters = if (totalChapterNum > 0) "已解析 $totalChapterNum 章" else "章节待解析"
    val started = durChapterIndex > 0 || durChapterPos > 0 || !durChapterTitle.isNullOrBlank()
    return if (started) "$chapters · 已读至第 ${durChapterIndex + 1} 章" else "$chapters · 未开始"
}

private fun Book.shortPath(): String = bookUrl
    .substringBefore('#')
    .replace("/storage/emulated/0/", "/sdcard/")
    .replace(Regex("/+"), "/")

@Composable
fun DuplicateCleanupSheet(
    show: Boolean,
    onDismissRequest: () -> Unit,
    viewModel: BookshelfViewModel = koinViewModel(),
) {
    val groups by viewModel.localDuplicates.collectAsStateWithLifecycle()
    LaunchedEffect(show) {
        if (show) viewModel.scanLocalDuplicates()
    }
    val scheme = MaterialTheme.colorScheme
    AppModalBottomSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        title = "清理重复本地书",
    ) {
        val data = groups
        when {
            data == null -> Column(
                Modifier.fillMaxWidth().padding(vertical = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.5.dp,
                    color = scheme.primary,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "正在扫描书架里的本地书籍…",
                    fontSize = 12.5.sp,
                    color = scheme.onSurfaceVariant,
                )
            }

            data.isEmpty() -> Column(
                Modifier.fillMaxWidth().padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(56.dp).clip(RoundedCornerShape(18.dp))
                        .background(scheme.primaryContainer.copy(alpha = 0.7f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✓", fontSize = 26.sp, fontWeight = FontWeight.Black, color = scheme.primary)
                }
                Spacer(Modifier.height(12.dp))
                Text("书架很干净，没有重复的本地书", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "同一文件被 /sdcard 与 /storage/emulated/0 两条路径重复导入时，会在这里列出并支持一键合并。",
                    fontSize = 11.5.sp,
                    color = scheme.onSurfaceVariant,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(14.dp))
                Surface(
                    onClick = { viewModel.scanLocalDuplicates() },
                    shape = RoundedCornerShape(999.dp),
                    color = scheme.surfaceContainerHigh,
                ) {
                    Text(
                        "重新扫描",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }

            else -> {
                val dupCount = data.sumOf { it.duplicates.size }
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.primaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                "发现 ${data.size} 组重复 · 共 $dupCount 条多余记录",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Black,
                                color = scheme.onSurface,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "同一本书只保留章节与阅读进度最完整的一条，其余记录从书架移除；手机里的 EPUB 原文件不会删除。",
                                fontSize = 11.sp,
                                color = scheme.onSurfaceVariant,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    data.forEach { group ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = scheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "《${group.keep.name}》",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Black,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "${group.keep.author.ifBlank { "佚名" }} · 共 ${group.duplicates.size + 1} 条",
                                        fontSize = 10.5.sp,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                BookDuplicateRow(book = group.keep, keep = true)
                                group.duplicates.forEach { dup ->
                                    Spacer(Modifier.height(5.dp))
                                    BookDuplicateRow(book = dup, keep = false)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        onClick = { viewModel.scanLocalDuplicates() },
                        shape = RoundedCornerShape(999.dp),
                        color = scheme.surfaceContainerHigh,
                    ) {
                        Text(
                            "重新扫描",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                    Surface(
                        onClick = {
                            viewModel.cleanupLocalDuplicates()
                            onDismissRequest()
                        },
                        shape = RoundedCornerShape(999.dp),
                        color = scheme.primary,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            "一键清理 $dupCount 条重复记录",
                            color = scheme.onPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(vertical = 11.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun BookDuplicateRow(book: Book, keep: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (keep) scheme.primaryContainer.copy(alpha = 0.32f) else scheme.errorContainer.copy(alpha = 0.22f))
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (keep) "保留" else "移除",
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (keep) scheme.primary else scheme.error,
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(if (keep) scheme.primary.copy(alpha = 0.12f) else scheme.error.copy(alpha = 0.10f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                book.progressLabel(),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                book.shortPath(),
                fontSize = 9.5.sp,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
