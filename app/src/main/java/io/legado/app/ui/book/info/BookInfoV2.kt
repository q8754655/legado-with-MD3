package io.legado.app.ui.book.info

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.R
import io.legado.app.data.entities.BookSource
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.icon.AppIcon
import io.legado.app.ui.widget.components.card.GlassCard
import io.legado.app.ui.widget.components.image.cover.CoilBookCover
import io.legado.app.ui.widget.components.modalBottomSheet.AppModalBottomSheet
import io.legado.app.ui.widget.components.text.AppText
import androidx.compose.ui.res.stringResource
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import io.legado.app.ui.widget.components.menu.AppAction
import io.legado.app.ui.widget.components.menu.AppActionGroup

private const val V2_MENU_PREFIX = "book_v2_"

/* -------------------------------------------------------------------------- */
/* v2 头图：封面主色渐变 + 书名暗纹 + 悬浮封面 + 标题/作者/来源/标签            */
/* -------------------------------------------------------------------------- */

@OptIn(ExperimentalLayoutApi::class, ExperimentalSharedTransitionApi::class)
@Composable
internal fun BookInfoHeroHeader(
    book: BookInfoBookUi,
    kindLabels: List<String>,
    onKindClick: (String, String) -> Unit,
    onCoverClick: () -> Unit,
    onCoverLongClick: () -> Unit,
    onOpenAuthor: (String) -> Unit,
    onBookNameClick: (Boolean) -> Unit,
    onOriginClick: () -> Unit,
    onNetworkCoverLoadError: () -> Unit,
    usesDefaultCover: Boolean,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    sharedCoverKey: String?,
) {
    val scheme = LegadoTheme.colorScheme
    val seed = LegadoTheme.seedColor.takeIf { it != Color.Unspecified } ?: scheme.primary
    val dark = LegadoTheme.isDark
    val heroTop = lerp(seed, Color.Black, if (dark) 0.45f else 0.22f)
    val heroMid = lerp(seed, Color.Black, if (dark) 0.55f else 0.10f)
    val onHero = Color.White
    val coverPath = if (usesDefaultCover) null else book.coverPath
    val coverDesc = stringResource(R.string.a11y_book_cover_actions, book.name)
    val hasProgress = book.durChapterIndex > 0 || book.durChapterPos > 0

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to heroTop,
                    0.55f to heroMid,
                    0.86f to lerp(heroMid, scheme.surface, 0.65f),
                    1f to scheme.surface,
                )
            )
    ) {
        // 放大的书名暗纹
        AppText(
            text = book.name.take(8),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 40.dp, end = 4.dp),
            color = Color.White.copy(alpha = 0.08f),
            fontSize = 66.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 20.dp, bottom = 18.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(104.dp)
                        .height(142.dp)
                        .shadow(
                            elevation = 14.dp,
                            shape = RoundedCornerShape(10.dp),
                            ambientColor = Color.Black.copy(alpha = 0.5f),
                            spotColor = Color.Black.copy(alpha = 0.5f),
                        )
                        .clip(RoundedCornerShape(10.dp))
                        .combinedClickable(
                            onClick = onCoverClick,
                            onLongClick = onCoverLongClick,
                        )
                        .semantics {
                            role = Role.Button
                            contentDescription = coverDesc
                        },
                ) {
                    CoilBookCover(
                        name = book.name,
                        author = book.author,
                        path = coverPath,
                        sourceOrigin = if (usesDefaultCover) null else book.origin,
                        bookUrl = book.bookUrl,
                        onError = { onNetworkCoverLoadError() },
                        modifier = Modifier.fillMaxSize(),
                        showLoadingPlaceholder = sharedCoverKey == null,
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                        sharedCoverKey = sharedCoverKey,
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AppText(
                        text = book.name,
                        modifier = Modifier.clickable { onBookNameClick(false) },
                        style = LegadoTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = onHero,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    AppText(
                        text = book.realAuthor.ifBlank { book.author },
                        modifier = Modifier.clickable { onOpenAuthor(book.realAuthor.ifBlank { book.author }) },
                        style = LegadoTheme.typography.bodyMedium,
                        color = onHero.copy(alpha = 0.88f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (book.isLocal) {
                        val format = book.originName.substringAfterLast(".", "").uppercase()
                        Surface(
                            color = Color.White.copy(alpha = 0.18f),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            AppText(
                                text = "本地 · ${format.ifBlank { "书籍" }}",
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                style = LegadoTheme.typography.labelMedium,
                                color = onHero,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                        }
                    } else {
                        AppText(
                            text = book.originName,
                            modifier = Modifier.clickable(onClick = onOriginClick),
                            style = LegadoTheme.typography.labelMedium,
                            color = onHero.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (book.totalChapterNum > 0) {
                            AppText(
                                text = "${book.totalChapterNum} 章",
                                style = LegadoTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = onHero,
                            )
                            AppText(
                                text = "  ·  ",
                                style = LegadoTheme.typography.labelLarge,
                                color = onHero.copy(alpha = 0.5f),
                            )
                        }
                        AppText(
                            text = if (hasProgress) "已读至第 ${book.durChapterIndex + 1} 章" else "尚未开始阅读",
                            style = LegadoTheme.typography.labelMedium,
                            color = onHero.copy(alpha = 0.85f),
                            maxLines = 1,
                        )
                    }
                    if (kindLabels.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            kindLabels.take(4).forEach { label ->
                                val (text, url) = parseKindTagLabel(label)
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White.copy(alpha = 0.16f))
                                        .then(
                                            if (url != null) {
                                                Modifier.clickable { onKindClick(text, url) }
                                            } else Modifier
                                        )
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    AppText(
                                        text = text,
                                        style = LegadoTheme.typography.labelSmall,
                                        color = onHero,
                                        maxLines = 1,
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

/* -------------------------------------------------------------------------- */
/* 主操作 + 继续阅读 + 3 个快捷块                                              */
/* -------------------------------------------------------------------------- */

@Composable
internal fun BookInfoActionsV2(
    state: BookInfoUiState,
    onIntent: (BookInfoIntent) -> Unit,
    onOpenMore: () -> Unit,
) {
    val book = state.book ?: return
    val scheme = LegadoTheme.colorScheme
    val hasProgress = book.durChapterIndex > 0 || book.durChapterPos > 0
    var awaitingShelfAddition by rememberSaveable { mutableStateOf(false) }
    var flashLabel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.inBookshelf) {
        if (awaitingShelfAddition && state.inBookshelf) {
            awaitingShelfAddition = false
            flashLabel = "已加入 · 再点可移除"
            kotlinx.coroutines.delay(1600)
            flashLabel = null
        } else if (!state.inBookshelf) {
            awaitingShelfAddition = false
        }
    }
    val conflict = !state.inBookshelf && state.shelfDuplicates.isNotEmpty()
    val shelfLabel = when {
        flashLabel != null -> flashLabel!!
        state.inBookshelf -> "已在书架"
        conflict -> "书架已有"
        else -> "加入书架"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(scheme.surface)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 主按钮：开始/继续阅读
            Surface(
                onClick = { onIntent(BookInfoIntent.ReadClick) },
                modifier = Modifier
                    .weight(1.5f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                color = scheme.primary,
                contentColor = scheme.onPrimary,
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(
                        imageVector = Icons.Default.Book,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = scheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    AppText(
                        text = if (hasProgress) "继续阅读" else "开始阅读",
                        style = LegadoTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onPrimary,
                        maxLines = 1,
                    )
                }
            }
            // 次按钮：加入书架
            Surface(
                onClick = {
                    if (!state.inBookshelf) awaitingShelfAddition = true
                    onIntent(BookInfoIntent.ShelfClick)
                },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                color = if (conflict) scheme.secondaryContainer else scheme.surfaceContainerLow,
                contentColor = if (conflict) scheme.onSecondaryContainer else scheme.onSurface,
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(
                        imageVector = when {
                            state.inBookshelf -> Icons.Default.Check
                            conflict -> Icons.Default.Shuffle
                            else -> Icons.Default.BookmarkAdd
                        },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = if (conflict) scheme.onSecondaryContainer else scheme.onSurface,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    AppText(
                        text = shelfLabel,
                        style = LegadoTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (conflict) scheme.onSecondaryContainer else scheme.onSurface,
                        maxLines = 1,
                    )
                }
            }
            // 更多菜单
            Surface(
                onClick = onOpenMore,
                modifier = Modifier.size(48.dp),
                shape = RoundedCornerShape(14.dp),
                color = scheme.surfaceContainerLow,
                contentColor = scheme.onSurface,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    AppIcon(
                        imageVector = Icons.Default.MoreHoriz,
                        contentDescription = "更多",
                        modifier = Modifier.size(22.dp),
                        tint = scheme.onSurface,
                    )
                }
            }
        }

        if (hasProgress) {
            ContinueReadingCard(book = book) { onIntent(BookInfoIntent.ReadClick) }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuickBlockCard(
                modifier = Modifier.weight(1f),
                icon = Icons.AutoMirrored.Outlined.FormatListBulleted,
                title = "目录",
                subtitle = if (book.totalChapterNum > 0) "共 ${book.totalChapterNum} 章" else "查看章节",
                onClick = { onIntent(BookInfoIntent.TocClick) },
            )
            QuickBlockCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.Groups,
                title = "角色",
                subtitle = if (state.characters.isNotEmpty()) {
                    "${state.characters.size} 位角色"
                } else {
                    "AI 识别 / 新建"
                },
                onClick = { onIntent(BookInfoIntent.CharacterListClick) },
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (book.isLocal) {
                QuickBlockCard(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.Refresh,
                    title = "重新解析",
                    subtitle = "刷新本地章节",
                    onClick = { onIntent(BookInfoIntent.MenuAction(BookInfoMenuAction.Refresh)) },
                )
            } else {
                QuickBlockCard(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.Code,
                    title = "换源",
                    subtitle = state.bookSource?.bookSourceName ?: "切换来源",
                    onClick = { onIntent(BookInfoIntent.ChangeSourceClick) },
                )
            }
            QuickBlockCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.Timeline,
                title = "阅读记录",
                subtitle = if (state.readRecordTotalTime > 0) {
                    "已读 ${(state.readRecordTotalTime / 60000L).coerceAtLeast(1L)} 分钟"
                } else {
                    "查看记录"
                },
                onClick = { onIntent(BookInfoIntent.ReadRecordClick) },
            )
        }
    }

}

@Composable
private fun ContinueReadingCard(
    book: BookInfoBookUi,
    onClick: () -> Unit,
) {
    val scheme = LegadoTheme.colorScheme
    val total = book.totalChapterNum.coerceAtLeast(1)
    val progress = ((book.durChapterIndex + 1).toFloat() / total).coerceIn(0f, 1f)
    val pct = (progress * 100).toInt()
    val chapterText = buildString {
        append("第 ${book.durChapterIndex + 1} 章")
        val title = book.durChapterTitle?.trim().orEmpty()
        if (title.isNotBlank() && !title.startsWith("第")) {
            append(" · ")
            append(title)
        }
    }
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        containerColor = scheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AppText(
                    text = "上次读到",
                    style = LegadoTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                AppText(
                    text = chapterText,
                    style = LegadoTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(scheme.surfaceContainerHighest),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(scheme.primary),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    AppText(
                        text = "$pct%",
                        style = LegadoTheme.typography.labelSmall,
                        color = scheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Surface(
                onClick = onClick,
                shape = RoundedCornerShape(18.dp),
                color = scheme.primary,
                contentColor = scheme.onPrimary,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppText(
                        text = "继续",
                        style = LegadoTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onPrimary,
                    )
                    AppIcon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = scheme.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickBlockCard(
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val scheme = LegadoTheme.colorScheme
    GlassCard(
        modifier = modifier,
        onClick = onClick,
        containerColor = scheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = scheme.primary,
                )
                Spacer(modifier = Modifier.width(4.dp))
                AppText(
                    text = title,
                    style = LegadoTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
            AppText(
                text = subtitle,
                style = LegadoTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 更多菜单底部弹层                                                             */
/* -------------------------------------------------------------------------- */

private data class MoreMenuEntry(
    val action: BookInfoMenuAction,
    val label: String,
    val icon: ImageVector,
    val checked: Boolean? = null,
    val subtitle: String? = null,
)

private data class MoreMenuSection(
    val title: String,
    val entries: List<MoreMenuEntry>,
)

/** 开关类动作点完后留在弹层里，方便连续查看状态；其余动作执行后收起。 */
private val STAY_OPEN_ACTIONS = setOf(
    BookInfoMenuAction.ToggleCanUpdate,
    BookInfoMenuAction.ToggleSplitLongChapter,
    BookInfoMenuAction.ToggleDeleteAlert,
    BookInfoMenuAction.ToggleReadRecordDisabled,
)

@Composable
private fun buildMoreMenuSections(state: BookInfoUiState): List<MoreMenuSection> {
    val book = state.book ?: return emptyList()
    val source = state.bookSourceUi
    val readMinutes = (state.readRecordTotalTime / 60000L).coerceAtLeast(0L)
    val readRecordSubtitle = if (readMinutes > 0) "已读 $readMinutes 分钟" else "查看本书阅读统计"
    fun entry(
        action: BookInfoMenuAction,
        label: String,
        icon: ImageVector,
        checked: Boolean? = null,
        subtitle: String? = null,
    ) = MoreMenuEntry(action, label, icon, checked, subtitle)

    val sections = mutableListOf<MoreMenuSection>()
    if (book.isLocal) {
        // 本地书籍：以「文件 / 书架」为主，不出现书源、源变量、允许更新等网络书配置
        val format = book.originName.substringAfterLast(".", "").uppercase()
        val reading = buildList {
            add(entry(BookInfoMenuAction.ReadRecord, "阅读记录", Icons.Default.Timeline, subtitle = readRecordSubtitle))
            if (state.inBookshelf) {
                add(entry(BookInfoMenuAction.Edit, "编辑书籍信息", Icons.Default.Edit, subtitle = "书名、作者、封面、分组与简介"))
                add(entry(BookInfoMenuAction.Top, "置顶到书架最前", Icons.Default.VerticalAlignTop))
                add(
                    entry(
                        BookInfoMenuAction.ToggleReadRecordDisabled,
                        "不记录阅读时长",
                        Icons.Default.VisibilityOff,
                        checked = book.disableReadRecord,
                        subtitle = "开启后本书不计入阅读时长与统计",
                    )
                )
            }
            add(
                entry(
                    BookInfoMenuAction.ToggleDeleteAlert,
                    "移出书架前提醒",
                    Icons.Default.Notifications,
                    checked = state.deleteAlertEnabled,
                )
            )
            add(
                entry(
                    BookInfoMenuAction.TogglePrivate,
                    stringResource(if (state.bookPrivate) R.string.private_unmark_book else R.string.private_mark_book),
                    if (state.bookPrivate) Icons.Default.LockOpen else Icons.Default.Lock,
                    checked = state.bookPrivate,
                )
            )
        }
        val localFile = buildList {
            add(
                entry(
                    BookInfoMenuAction.Refresh,
                    "重新解析文件",
                    Icons.Default.Refresh,
                    subtitle = "重新扫描本地${if (format.isNotBlank()) " $format " else ""}目录与章节",
                )
            )
            if (book.type and io.legado.app.constant.BookType.text > 0) {
                add(
                    entry(
                        BookInfoMenuAction.ToggleSplitLongChapter,
                        stringResource(R.string.split_long_chapter),
                        Icons.Default.ContentCut,
                        checked = book.splitLongChapter,
                        subtitle = "按字数把超长章节拆成多章",
                    )
                )
            }
            add(
                entry(
                    BookInfoMenuAction.ClearCache,
                    "清理本书缓存",
                    Icons.Default.DeleteSweep,
                    subtitle = "只清缓存，不会删除本地原文件",
                )
            )
            if (io.legado.app.help.book.supportsOrphanRecovery(book.type)) {
                add(
                    entry(
                        BookInfoMenuAction.CacheRecovery,
                        stringResource(R.string.feature_orphan_recovery_book_menu),
                        Icons.Default.Restore,
                        subtitle = "从残留缓存恢复缺失章节",
                    )
                )
            }
        }
        val webDav = listOf(
            entry(BookInfoMenuAction.SyncRemote, "从网盘同步", Icons.Default.CloudSync, subtitle = "WebDAV · 拉取云端更新"),
            entry(BookInfoMenuAction.Upload, "上传到网盘", Icons.Default.CloudUpload, subtitle = "WebDAV · 备份本书到云端"),
        )
        val more = listOf(
            entry(BookInfoMenuAction.ShowLog, stringResource(R.string.log), Icons.Default.Article),
        )
        sections += MoreMenuSection("阅读与书架", reading)
        sections += MoreMenuSection("本地文件", localFile)
        sections += MoreMenuSection("网盘备份", webDav)
        sections += MoreMenuSection("其他", more)
    } else {
        // 网络书籍：阅读更新 / 书源 / 书架 / 缓存日志 分组管理
        val update = buildList {
            add(
                entry(
                    BookInfoMenuAction.Refresh,
                    "刷新目录与章节",
                    Icons.Default.Refresh,
                    subtitle = "从「${state.bookSource?.bookSourceName ?: book.originName}」重新获取目录",
                )
            )
            add(
                entry(
                    BookInfoMenuAction.ToggleCanUpdate,
                    stringResource(R.string.allow_update),
                    Icons.Default.Update,
                    checked = book.canUpdate,
                    subtitle = "有更新时提示并自动检查新章节",
                )
            )
            if (source?.hasLogin == true) {
                add(entry(BookInfoMenuAction.Login, stringResource(R.string.login), Icons.Default.Login))
            }
            if (source?.hasCustomButton == true) {
                add(entry(BookInfoMenuAction.CustomButton, stringResource(R.string.custom_button), Icons.Default.TouchApp))
            }
        }
        val sourceGroup = buildList {
            add(
                entry(
                    BookInfoMenuAction.SetSourceVariable,
                    stringResource(R.string.set_source_variable),
                    Icons.Default.Tune,
                    subtitle = "仅作用于本书所属书源",
                )
            )
            add(
                entry(
                    BookInfoMenuAction.SetBookVariable,
                    stringResource(R.string.set_book_variable),
                    Icons.Default.Settings,
                    subtitle = "仅作用于本书",
                )
            )
            add(entry(BookInfoMenuAction.CopyBookUrl, stringResource(R.string.copy_book_url), Icons.Default.Link))
            add(
                entry(
                    BookInfoMenuAction.CopyTocUrl,
                    stringResource(R.string.copy_toc_url),
                    Icons.AutoMirrored.Outlined.FormatListBulleted,
                )
            )
        }
        val shelf = buildList {
            if (state.inBookshelf) {
                add(entry(BookInfoMenuAction.Edit, "编辑书籍信息", Icons.Default.Edit, subtitle = "书名、作者、封面、分组与简介"))
                add(entry(BookInfoMenuAction.Top, "置顶到书架最前", Icons.Default.VerticalAlignTop))
            }
            add(entry(BookInfoMenuAction.ReadRecord, "阅读记录", Icons.Default.Timeline, subtitle = readRecordSubtitle))
            if (state.inBookshelf) {
                add(
                    entry(
                        BookInfoMenuAction.ToggleReadRecordDisabled,
                        "不记录阅读时长",
                        Icons.Default.VisibilityOff,
                        checked = book.disableReadRecord,
                        subtitle = "开启后本书不计入阅读时长与统计",
                    )
                )
            }
            add(
                entry(
                    BookInfoMenuAction.ToggleDeleteAlert,
                    "移出书架前提醒",
                    Icons.Default.Notifications,
                    checked = state.deleteAlertEnabled,
                )
            )
            add(
                entry(
                    BookInfoMenuAction.TogglePrivate,
                    stringResource(if (state.bookPrivate) R.string.private_unmark_book else R.string.private_mark_book),
                    if (state.bookPrivate) Icons.Default.LockOpen else Icons.Default.Lock,
                    checked = state.bookPrivate,
                )
            )
        }
        val cache = buildList {
            add(
                entry(
                    BookInfoMenuAction.ClearCache,
                    stringResource(R.string.clear_cache),
                    Icons.Default.DeleteSweep,
                    subtitle = "清理本书已缓存的章节正文",
                )
            )
            if (io.legado.app.help.book.supportsOrphanRecovery(book.type)) {
                add(
                    entry(
                        BookInfoMenuAction.CacheRecovery,
                        stringResource(R.string.feature_orphan_recovery_book_menu),
                        Icons.Default.Restore,
                    )
                )
            }
            add(entry(BookInfoMenuAction.ShowLog, stringResource(R.string.log), Icons.Default.Article))
        }
        sections += MoreMenuSection("阅读与更新", update)
        sections += MoreMenuSection("书源", sourceGroup)
        sections += MoreMenuSection("书架", shelf)
        sections += MoreMenuSection("缓存与日志", cache)
    }
    return sections
}

@Composable
internal fun BookInfoMoreSheetV2(
    state: BookInfoUiState,
    onDismiss: () -> Unit,
    onAction: (BookInfoMenuAction) -> Unit,
) {
    val book = state.book
    val scheme = LegadoTheme.colorScheme
    val sections = buildMoreMenuSections(state)
    AppModalBottomSheet(
        show = true,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 18.dp),
        ) {
            if (book != null) {
                MoreSheetHeader(state)
                Spacer(modifier = Modifier.height(10.dp))
            }
            sections.forEach { section ->
                AppText(
                    text = section.title,
                    modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 6.dp),
                    style = LegadoTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurfaceVariant,
                )
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = scheme.surfaceContainerLow,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        section.entries.forEachIndexed { index, item ->
                            if (index > 0) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 56.dp, end = 12.dp)
                                        .height(0.6.dp)
                                        .background(scheme.outlineVariant.copy(alpha = 0.35f)),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (item.action !in STAY_OPEN_ACTIONS) onDismiss()
                                        onAction(item.action)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(scheme.primary.copy(alpha = 0.10f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AppIcon(
                                        imageVector = item.icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(17.dp),
                                        tint = scheme.primary,
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    AppText(
                                        text = item.label,
                                        style = LegadoTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!item.subtitle.isNullOrBlank()) {
                                        AppText(
                                            text = item.subtitle!!,
                                            style = LegadoTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (item.checked != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (item.checked) scheme.primary else scheme.surfaceContainerHighest
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (item.checked) {
                                            AppIcon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "已开启",
                                                modifier = Modifier.size(14.dp),
                                                tint = scheme.onPrimary,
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
    }
}

@Composable
private fun MoreSheetHeader(state: BookInfoUiState) {
    val book = state.book ?: return
    val scheme = LegadoTheme.colorScheme
    val local = book.isLocal
    val format = book.originName.substringAfterLast(".", "").uppercase()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp, 60.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(scheme.primaryContainer),
            ) {
                CoilBookCover(
                    name = book.name,
                    author = book.author,
                    path = book.coverPath,
                    sourceOrigin = book.origin,
                    bookUrl = book.bookUrl,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                AppText(
                    text = book.name,
                    style = LegadoTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AppText(
                    text = book.realAuthor.ifBlank { book.author }.ifBlank { "佚名" },
                    style = LegadoTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (local) scheme.primary else scheme.secondaryContainer,
                    ) {
                        AppText(
                            text = if (local) "本地 · ${format.ifBlank { "书籍" }}" else "书源",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = LegadoTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (local) scheme.onPrimary else scheme.onSecondaryContainer,
                            maxLines = 1,
                        )
                    }
                    AppText(
                        text = if (local) {
                            "共 ${book.totalChapterNum} 章"
                        } else {
                            "${book.originName} · 共 ${book.totalChapterNum} 章"
                        },
                        style = LegadoTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 简介 / 最新章节 白卡                                                         */
/* -------------------------------------------------------------------------- */

@Composable
internal fun BookInfoSummaryV2(
    book: BookInfoBookUi,
    state: BookInfoUiState,
    onIntent: (BookInfoIntent) -> Unit,
    onJumpToAnotherApp: (android.net.Uri) -> Unit,
    onIntroButtonClick: (name: String, click: String) -> Unit,
    onIntroImageClick: (click: String) -> Unit,
    onIntroImageLongClick: (source: String) -> Unit,
) {
    val scheme = LegadoTheme.colorScheme
    val introContent = remember(book.intro) { parseBookInfoIntro(book.intro) }
    var introExpanded by rememberSaveable(book.bookUrl) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 简介卡
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            containerColor = scheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppText(
                        text = "简介",
                        modifier = Modifier.weight(1f),
                        style = LegadoTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    if (introContent is BookInfoIntroContent.Plain &&
                        (introContent.text.length > 90 || introContent.text.count { it == '\n' } >= 3)
                    ) {
                        AppText(
                            text = if (introExpanded) "收起" else "展开全部 ›",
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { introExpanded = !introExpanded }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            style = LegadoTheme.typography.labelMedium,
                            color = scheme.primary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                when (introContent) {
                    is BookInfoIntroContent.Plain -> if (introExpanded) {
                        AppText(
                            text = introContent.text,
                            style = LegadoTheme.typography.bodyMedium,
                        )
                    } else {
                        AppText(
                            text = introContent.text,
                            style = LegadoTheme.typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    else -> BookInfoIntro(
                        intro = book.intro,
                        baseUrl = book.bookUrl
                            .takeIf { it.startsWith("http", true) }
                            ?.substringBefore(","),
                        bookSource = state.bookSource,
                        onJumpToAnotherApp = onJumpToAnotherApp,
                        onButtonClick = onIntroButtonClick,
                        onImageClick = onIntroImageClick,
                        onImageLongClick = onIntroImageLongClick,
                    )
                }
            }
        }
        // 备注卡
        book.remark?.takeIf { it.isNotBlank() }?.let { remark ->
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onIntent(BookInfoIntent.RemarkClick) },
                containerColor = scheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AppText(
                        text = "我的备注",
                        style = LegadoTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    AppText(
                        text = remark,
                        style = LegadoTheme.typography.labelMediumEmphasized,
                    )
                }
            }
        }
        // 最新章节卡
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            containerColor = scheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppText(
                        text = "最新章节",
                        modifier = Modifier.weight(1f),
                        style = LegadoTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    if (state.tocLoadFailed) {
                        AppText(
                            text = stringResource(R.string.error_load_toc),
                            style = LegadoTheme.typography.labelSmall,
                            color = scheme.error,
                        )
                    }
                }
                AppText(
                    text = book.latestChapterTitle?.takeIf { it.isNotBlank() } ?: "暂无章节",
                    style = LegadoTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val readText = when {
                    book.durChapterIndex == 0 && book.durChapterPos == 0 -> stringResource(R.string.is_unread)
                    book.durChapterIndex + 1 == book.totalChapterNum && book.totalChapterNum > 0 -> "已读完"
                    else -> stringResource(R.string.read_chapter_index, book.durChapterIndex + 1)
                }
                val format = book.originName.substringAfterLast(".", "").uppercase()
                val metaLine = if (book.isLocal) {
                    "本地${if (format.isNotBlank()) " $format" else ""} · 共 ${book.totalChapterNum} 章 · $readText"
                } else {
                    "来源 ${book.originName} · 共 ${book.totalChapterNum} 章 · $readText"
                }
                AppText(
                    text = metaLine,
                    style = LegadoTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 大事记时间线 / 作品设定卡                                                     */
/* -------------------------------------------------------------------------- */

@Composable
internal fun BookInfoEventsTimeline(
    events: ImmutableList<BookInfoEventUi>,
    onViewAllClick: () -> Unit,
) {
    if (events.isEmpty()) return
    val scheme = LegadoTheme.colorScheme
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        containerColor = scheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText(
                    text = "大事记",
                    style = LegadoTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.width(6.dp))
                AppText(
                    text = "共 ${events.size} 条",
                    modifier = Modifier.weight(1f),
                    style = LegadoTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                AppIcon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = "查看全部",
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onViewAllClick),
                    tint = scheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            events.take(4).forEachIndexed { index, event ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.width(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(modifier = Modifier.height(5.dp))
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(scheme.primary),
                        )
                        if (index != events.take(4).lastIndex) {
                            Box(
                                modifier = Modifier
                                    .width(1.5.dp)
                                    .height(42.dp)
                                    .background(scheme.outlineVariant),
                            )
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppText(
                                text = event.chapterTitle.ifBlank { event.characterName.ifBlank { "事件" } },
                                style = LegadoTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (event.eventTimeText.isNotBlank()) {
                                Spacer(modifier = Modifier.width(6.dp))
                                AppText(
                                    text = event.eventTimeText,
                                    style = LegadoTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                        AppText(
                            text = event.content,
                            style = LegadoTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun BookInfoKnowledgeCard(
    entries: ImmutableList<BookInfoKnowledgeUi>,
    onViewAllClick: () -> Unit,
) {
    if (entries.isEmpty()) return
    val scheme = LegadoTheme.colorScheme
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        containerColor = scheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText(
                    text = "作品设定",
                    style = LegadoTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.width(6.dp))
                AppText(
                    text = "共 ${entries.size} 条",
                    modifier = Modifier.weight(1f),
                    style = LegadoTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                AppIcon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = "查看全部",
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onViewAllClick),
                    tint = scheme.onSurfaceVariant,
                )
            }
            entries.take(3).forEach { entry ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppText(
                            text = entry.title,
                            style = LegadoTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (entry.type.isNotBlank()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            AppText(
                                text = entry.type,
                                style = LegadoTheme.typography.labelSmall,
                                color = scheme.primary,
                                maxLines = 1,
                            )
                        }
                    }
                    if (entry.summary.isNotBlank()) {
                        AppText(
                            text = entry.summary,
                            style = LegadoTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
