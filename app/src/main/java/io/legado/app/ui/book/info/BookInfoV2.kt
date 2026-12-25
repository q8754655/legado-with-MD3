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
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Timeline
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
                    AppText(
                        text = book.originName,
                        modifier = Modifier.clickable(onClick = onOriginClick),
                        style = LegadoTheme.typography.labelMedium,
                        color = onHero.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
) {
    val book = state.book ?: return
    val scheme = LegadoTheme.colorScheme
    var showMore by remember { mutableStateOf(false) }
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
                onClick = { showMore = true },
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
                .fillMaxWidth()
                .padding(bottom = 6.dp),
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
                icon = Icons.Default.Code,
                title = "换源",
                subtitle = state.bookSource?.bookSourceName ?: "切换来源",
                onClick = { onIntent(BookInfoIntent.ChangeSourceClick) },
            )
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

    if (showMore) {
        BookInfoMoreSheetV2(
            state = state,
            onDismiss = { showMore = false },
            onAction = { action ->
                showMore = false
                onIntent(BookInfoIntent.MenuAction(action))
            },
        )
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

@Composable
private fun buildV2MenuActions(state: BookInfoUiState): ImmutableList<AppAction> {
    val book = state.book
    val source = state.bookSourceUi
    val actions = buildList {
        fun add(name: BookInfoMenuAction, label: String, checked: Boolean? = null) {
            add(
                AppAction(
                    id = "$V2_MENU_PREFIX${name.name}",
                    label = label,
                    checked = checked,
                )
            )
        }
        if (source?.hasCustomButton == true) {
            add(BookInfoMenuAction.CustomButton, stringResource(R.string.custom_button))
        }
        if (state.inBookshelf) {
            add(BookInfoMenuAction.Edit, stringResource(R.string.edit))
        }
        add(BookInfoMenuAction.Refresh, stringResource(R.string.refresh))
        add(BookInfoMenuAction.ReadRecord, stringResource(R.string.read_record))
        if (state.inBookshelf && book != null) {
            add(
                BookInfoMenuAction.ToggleReadRecordDisabled,
                stringResource(R.string.book_disable_read_record),
                book.disableReadRecord,
            )
        }
        if (book?.isLocal == true) {
            add(BookInfoMenuAction.SyncRemote, stringResource(R.string.re_sync_webdav))
            add(BookInfoMenuAction.Upload, stringResource(R.string.upload_to_remote))
        }
        if (source?.hasLogin == true) {
            add(BookInfoMenuAction.Login, stringResource(R.string.login))
        }
        if (source != null) {
            add(BookInfoMenuAction.SetSourceVariable, stringResource(R.string.set_source_variable))
            add(BookInfoMenuAction.SetBookVariable, stringResource(R.string.set_book_variable))
            add(BookInfoMenuAction.CopyBookUrl, stringResource(R.string.copy_book_url))
            add(BookInfoMenuAction.CopyTocUrl, stringResource(R.string.copy_toc_url))
        }
        add(BookInfoMenuAction.Top, stringResource(R.string.to_top))
        if (book?.isLocal == false) {
            add(BookInfoMenuAction.ToggleCanUpdate, stringResource(R.string.allow_update), book.canUpdate)
        }
        add(BookInfoMenuAction.ToggleDeleteAlert, stringResource(R.string.delete_alert), state.deleteAlertEnabled)
        add(BookInfoMenuAction.ClearCache, stringResource(R.string.clear_cache))
        if (book != null && io.legado.app.help.book.supportsOrphanRecovery(book.type)) {
            add(BookInfoMenuAction.CacheRecovery, stringResource(R.string.feature_orphan_recovery_book_menu))
        }
        add(BookInfoMenuAction.ShowLog, stringResource(R.string.log))
        add(
            BookInfoMenuAction.TogglePrivate,
            stringResource(if (state.bookPrivate) R.string.private_unmark_book else R.string.private_mark_book),
            state.bookPrivate,
        )
    }
    return actions.toImmutableList()
}

@Composable
private fun BookInfoMoreSheetV2(
    state: BookInfoUiState,
    onDismiss: () -> Unit,
    onAction: (BookInfoMenuAction) -> Unit,
) {
    val actions = buildV2MenuActions(state)
    AppModalBottomSheet(
        show = true,
        onDismissRequest = onDismiss,
        title = state.book?.name ?: "更多",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
        ) {
            actions.forEach { action ->
                val menuAction = BookInfoMenuAction.entries
                    .firstOrNull { action.id == "$V2_MENU_PREFIX${it.name}" } ?: return@forEach
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onAction(menuAction) }
                        .padding(horizontal = 20.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppText(
                        text = action.label,
                        modifier = Modifier.weight(1f),
                        style = LegadoTheme.typography.bodyLarge,
                    )
                    if (action.checked == true) {
                        AppIcon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = LegadoTheme.colorScheme.primary,
                        )
                    }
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
                AppText(
                    text = "来源 ${book.originName} · 共 ${book.totalChapterNum} 章 · $readText",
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
