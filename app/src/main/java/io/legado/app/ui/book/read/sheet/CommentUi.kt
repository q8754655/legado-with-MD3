package io.legado.app.ui.book.read.sheet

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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

/** 单条书友评论：头像 + 昵称 + 正文 +（楼中楼引用）+ 日期/点赞。 */
@Composable
internal fun CommentEntry(
    item: ChapterCommentRepository.CommentItem,
    modifier: Modifier = Modifier,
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
            AppText(
                text = item.content,
                style = LegadoTheme.typography.bodyMedium,
                color = cs.onSurface,
            )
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
