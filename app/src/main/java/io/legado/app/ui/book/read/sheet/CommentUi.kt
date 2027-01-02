package io.legado.app.ui.book.read.sheet

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import io.legado.app.model.chaptercomment.ChapterCommentRepository
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.text.AppText

/**
 * 本章说弹层（整章 / 单段）共用的小组件：头像、原文引用卡、站点标签、单条评论、分隔线。
 * 统一放在这里，两处弹层观感一致，避免一边改了另一边还是旧样子。
 */

/** 本章说弹层固定正文高度：不管 1 条还是 50 条评论，面板高度不变（对齐起点原版）。 */
@Composable
internal fun commentSheetBodyHeight(): Dp {
    val containerHeight = LocalWindowInfo.current.containerSize.height
    return with(LocalDensity.current) { containerHeight.toDp() } * 0.62f
}

/** 圆形头像：图片加载完成前/失败时显示昵称首字 + 主题色底，不留空洞。 */
@Composable
internal fun CommentAvatar(
    url: String,
    name: String,
    size: Dp = 38.dp,
) {
    val cs = LegadoTheme.colorScheme
    val palette = remember(cs.primaryContainer, cs.secondaryContainer, cs.tertiaryContainer) {
        listOf(
            cs.primaryContainer to cs.onPrimaryContainer,
            cs.secondaryContainer to cs.onSecondaryContainer,
            cs.tertiaryContainer to cs.onTertiaryContainer,
        )
    }
    val initial = remember(name) {
        name.trim().firstOrNull()?.toString()?.takeIf { it.isNotBlank() } ?: "书"
    }
    val (bg, fg) = palette[(name.hashCode() and 0x7fffffff) % palette.size]
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        AppText(
            text = initial,
            style = LegadoTheme.typography.labelLarge,
            color = fg,
            fontWeight = FontWeight.Medium,
        )
        if (url.isNotBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .clip(CircleShape),
            )
        }
    }
}

/** 小标签（起点 / 段落 N / 章评）：淡主题色底 + 主题色字。 */
@Composable
internal fun CommentTag(
    text: String,
    modifier: Modifier = Modifier,
) {
    val cs = LegadoTheme.colorScheme
    AppText(
        text = text,
        style = LegadoTheme.typography.labelSmall,
        color = cs.primary,
        fontWeight = FontWeight.Medium,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(cs.primary.copy(alpha = 0.12f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

/** 原文引用卡：左侧主题色竖条 + 小标题 + 正文摘录，替代原来干巴巴的「原文：…」一行。 */
@Composable
internal fun CommentQuoteCard(
    text: String,
    label: String = "原文",
    modifier: Modifier = Modifier,
    maxLines: Int = 3,
) {
    val cs = LegadoTheme.colorScheme
    val accent = cs.primary.copy(alpha = 0.7f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(cs.surfaceContainerHigh)
            .drawBehind {
                val barW = 3.dp.toPx()
                val inset = 10.dp.toPx()
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(0f, inset),
                    size = Size(barW, size.height - inset * 2f),
                    cornerRadius = CornerRadius(barW / 2f),
                )
            }
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    ) {
        AppText(
            text = label,
            style = LegadoTheme.typography.labelSmall,
            color = cs.primary,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(3.dp))
        AppText(
            text = text,
            style = LegadoTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val QIDIAN_FACE_TOKEN = Regex("""\[fn=(\d{1,2})]""")

/**
 * 评论正文：起点 [fn=N]（1..64）表情渲染成内联小图，其余原样显示。
 * [prefix] 用于楼中楼一行里先拼「昵称 回复 某人：」。
 */
@Composable
internal fun CommentRichText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    emojiSize: Dp = 20.dp,
    prefix: androidx.compose.ui.text.AnnotatedString? = null,
) {
    val emojiMatches = remember(text) {
        QIDIAN_FACE_TOKEN.findAll(text).mapNotNull { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val url = ChapterCommentRepository.qidianEmojiUrl(n) ?: return@mapNotNull null
            Triple(m.range.first, m.range.last, url)
        }.toList()
    }
    if (emojiMatches.isEmpty() && prefix == null) {
        AppText(text = text, style = style, color = color, modifier = modifier)
        return
    }
    val annotated = remember(text, prefix) {
        buildAnnotatedString {
            prefix?.let { append(it) }
            var last = 0
            emojiMatches.forEachIndexed { idx, (start, end, _) ->
                if (start > last) append(text.substring(last, start))
                appendInlineContent("fn_$idx", "[表情]")
                last = end + 1
            }
            if (last < text.length) append(text.substring(last))
        }
    }
    val density = LocalDensity.current
    val inline = remember(emojiMatches, emojiSize, density) {
        val emojiTextSize = with(density) { emojiSize.toSp() }
        emojiMatches.mapIndexed { idx, (_, _, url) ->
            "fn_$idx" to InlineTextContent(
                Placeholder(
                    width = emojiTextSize,
                    height = emojiTextSize,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.Center,
                )
            ) {
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }.toMap()
    }
    BasicText(
        text = annotated,
        modifier = modifier,
        style = style.copy(color = color),
        inlineContent = inline,
    )
}

/** 书友配图 / 表情包图片：按原图比例限宽高显示，点开大图预览。 */
@Composable
private fun CommentImage(
    url: String,
    modifier: Modifier = Modifier,
    maxWidth: Dp = 168.dp,
    maxHeight: Dp = 188.dp,
) {
    var preview by remember(url) { mutableStateOf(false) }
    AsyncImage(
        model = url,
        contentDescription = "书友配图",
        contentScale = ContentScale.Fit,
        modifier = modifier
            .sizeIn(minWidth = 56.dp, minHeight = 56.dp, maxWidth = maxWidth, maxHeight = maxHeight)
            .clip(RoundedCornerShape(10.dp))
            .clickable { preview = true },
    )
    if (preview) {
        Dialog(onDismissRequest = { preview = false }) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp, max = 560.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black)
                    .clickable { preview = false },
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * 单条书友评论：头像 + 昵称 + 正文（表情内联）+ 配图 +（楼中楼引用）+ 日期/点赞 + 楼中楼回复。
 * [replyLoader] 非空且该评论有楼中楼时，点「查看全部 N 条回复」按需分页拉取（起点 quotereviewlist）。
 */
@Composable
internal fun CommentEntry(
    item: ChapterCommentRepository.CommentItem,
    modifier: Modifier = Modifier,
    replyLoader: (suspend (reviewId: String, page: Int) -> ChapterCommentRepository.ReplyPage)? = null,
) {
    val cs = LegadoTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CommentAvatar(url = item.avatar, name = item.nickName)
        Column(Modifier.weight(1f)) {
            AppText(
                text = item.nickName,
                style = LegadoTheme.typography.labelLarge,
                color = cs.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            if (item.content.isNotBlank()) {
                CommentRichText(
                    text = item.content,
                    style = LegadoTheme.typography.bodyMedium,
                    color = cs.onSurface,
                )
            }
            if (item.imageUrl.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                CommentImage(url = item.imageUrl)
            }
            if (item.quoteContent.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                AppText(
                    text = "回复：${item.quoteContent}",
                    style = LegadoTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(cs.surfaceContainerHigh)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            Spacer(Modifier.height(7.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText(
                    text = item.time,
                    style = LegadoTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant.copy(alpha = 0.8f),
                )
                Spacer(Modifier.weight(1f))
                if (item.likeCount > 0) {
                    Icon(
                        imageVector = Icons.Filled.ThumbUp,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    AppText(
                        text = item.likeCount.toString(),
                        style = LegadoTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            if (item.replyCount > 0 || item.replies.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                CommentReplyBlock(item = item, replyLoader = replyLoader)
            }
        }
    }
}

/** 楼中楼：默认显示预览（最多 2 条），点「查看全部 N 条回复」拉全量后替换；可收起。 */
@Composable
private fun CommentReplyBlock(
    item: ChapterCommentRepository.CommentItem,
    replyLoader: (suspend (reviewId: String, page: Int) -> ChapterCommentRepository.ReplyPage)?,
) {
    val cs = LegadoTheme.colorScheme
    val total = maxOf(item.replyCount, item.replies.size)
    var expanded by remember(item.id) { mutableStateOf(false) }
    var retry by remember(item.id) { mutableIntStateOf(0) }
    var loading by remember(item.id) { mutableStateOf(false) }
    var loaded by remember(item.id) { mutableStateOf<List<ChapterCommentRepository.CommentItem>?>(null) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }
    val fullLoaded = loaded != null
    val shown = if (expanded && fullLoaded) loaded.orEmpty() else item.replies
    val remain = total - shown.size

    LaunchedEffect(expanded, retry) {
        if (!expanded || loaded != null) return@LaunchedEffect
        val loader = replyLoader ?: return@LaunchedEffect
        loading = true
        error = null
        val all = mutableListOf<ChapterCommentRepository.CommentItem>()
        var page = 1
        var ok = true
        while (page <= 30) {
            val r = loader(item.id, page)
            if (!r.ok) {
                ok = false
                error = r.message.ifBlank { "回复加载失败" }
                break
            }
            all += r.items
            if (r.isEnd || r.items.isEmpty()) break
            page++
        }
        loading = false
        if (ok) loaded = all.distinctBy { it.id.ifBlank { "${it.nickName}_${it.content.hashCode()}" } }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(cs.surfaceContainerHigh)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        shown.forEach { r -> CommentReplyLine(r) }
        when {
            loading -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.5.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                    AppText(
                        text = "正在加载回复…",
                        style = LegadoTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            error != null -> {
                AppText(
                    text = "$error，点此重试",
                    style = LegadoTheme.typography.labelSmall,
                    color = cs.primary,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable { retry++ },
                )
            }

            expanded && fullLoaded -> {
                if (remain > 0) {
                    AppText(
                        text = "还有 $remain 条回复未显示",
                        style = LegadoTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                AppText(
                    text = "收起回复",
                    style = LegadoTheme.typography.labelSmall,
                    color = cs.primary,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable { expanded = false },
                )
            }

            total > shown.size -> {
                AppText(
                    text = "查看全部 $total 条回复",
                    style = LegadoTheme.typography.labelSmall,
                    color = cs.primary,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable(enabled = replyLoader != null) { expanded = true },
                )
            }
        }
    }
}

/** 楼中楼一行：昵称 回复 某人：正文（表情内联）。 */
@Composable
private fun CommentReplyLine(r: ChapterCommentRepository.CommentItem) {
    val cs = LegadoTheme.colorScheme
    val prefix = remember(r.nickName, r.replyToName) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = cs.onSurfaceVariant, fontWeight = FontWeight.Medium)) {
                append(r.nickName)
            }
            if (r.replyToName.isNotBlank()) {
                withStyle(SpanStyle(color = cs.onSurfaceVariant.copy(alpha = 0.85f))) {
                    append(" 回复 ")
                }
                withStyle(SpanStyle(color = cs.onSurfaceVariant, fontWeight = FontWeight.Medium)) {
                    append(r.replyToName)
                }
            }
            withStyle(SpanStyle(color = cs.onSurfaceVariant.copy(alpha = 0.85f))) {
                append("：")
            }
        }
    }
    Column {
        CommentRichText(
            text = r.content,
            style = LegadoTheme.typography.bodySmall,
            color = cs.onSurface,
            emojiSize = 18.dp,
            prefix = prefix,
        )
        if (r.imageUrl.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            CommentImage(url = r.imageUrl, maxWidth = 112.dp, maxHeight = 128.dp)
        }
    }
}

/** 评论之间的细分隔线，从正文列（头像右侧）开始，避免横线穿过头像。 */
@Composable
internal fun CommentDivider() {
    val cs = LegadoTheme.colorScheme
    Row(Modifier.fillMaxWidth()) {
        Spacer(Modifier.width(48.dp))
        Box(
            Modifier
                .weight(1f)
                .height(1.dp)
                .background(cs.outlineVariant.copy(alpha = 0.45f)),
        )
    }
}
