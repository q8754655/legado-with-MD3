package io.legado.app.ui.main.bookshelf

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.legado.app.R
import io.legado.app.data.entities.BookGroup
import io.legado.app.help.autoimport.LocalFolderGroups
import io.legado.app.ui.book.group.GroupDeleteConfirmDialog
import io.legado.app.ui.book.group.GroupEditContent
import io.legado.app.ui.book.group.groupDeleteAction
import io.legado.app.ui.book.group.groupResetCoverAction
import io.legado.app.ui.book.group.GroupViewModel
import io.legado.app.ui.main.bookshelf.autoGroup.AiAutoGroupSheet
import io.legado.app.ui.tagGroupRule.TagGroupRuleEditSheet
import io.legado.app.ui.tagGroupRule.TagGroupRuleIntent
import io.legado.app.ui.tagGroupRule.TagGroupRuleViewModel
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.TinySwitch
import io.legado.app.ui.widget.components.card.GlassCard
import io.legado.app.ui.widget.components.icon.AppIcon
import io.legado.app.ui.widget.components.icon.AppIcons
import io.legado.app.ui.widget.components.modalBottomSheet.AppModalBottomSheet
import io.legado.app.ui.widget.components.modalBottomSheet.SheetAction
import io.legado.app.ui.widget.components.modalBottomSheet.SheetMenuAction
import io.legado.app.ui.widget.components.reorderAccessibility
import io.legado.app.ui.widget.components.text.AppText
import io.legado.app.utils.move
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.koin.androidx.compose.koinViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyGridState
import sh.calvin.reorderable.rememberReorderableLazyGridState

/** 分组卡片最小宽度，常规手机为两列，更宽的屏幕按可用宽度自动增加列数。 */
private val GroupCardMinWidth = 160.dp

/** 系统内置的智能分组（在读/未读/已读/小说/漫画/视频等），统一收进「内置分组」页单独管理。 */
private val BuiltinGroupIds = setOf(
    BookGroup.IdReading,
    BookGroup.IdUnread,
    BookGroup.IdReadFinished,
    BookGroup.IdReadFinishedUpdate,
    BookGroup.IdReadFinishedComplete,
    BookGroup.IdText,
    BookGroup.IdManga,
    BookGroup.IdVideo,
    BookGroup.IdAudio,
    BookGroup.IdNetNone,
    BookGroup.IdLocalNone,
    BookGroup.IdError,
)

/** 一个「频道」：频道根分组（如「起点」）+ 其下「起点·分类」子分组。 */
private data class ChannelEntry(
    val name: String,
    val root: BookGroup?,
    val children: List<BookGroup>,
    val order: Int,
)

/** 列表里的一行卡片（频道 / 分类 / 内置分组统一渲染）。 */
private data class ManageRow(
    val key: Any,
    val title: String,
    val subtitle: String,
    val show: Boolean,
    val group: BookGroup?,
    /** 置顶不可拖动的行（「全部」固定第一） */
    val pinned: Boolean = false,
    /** 频道总览层：点卡片是「进入频道」而不是编辑分组 */
    val entersChannel: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupManageSheet(
    show: Boolean,
    onDismissRequest: () -> Unit,
    /** 打开时直接进入的频道名（null=频道总览一级；起点/番茄等=直接看该频道的二级题材） */
    initialChannel: String? = null,
    viewModel: GroupViewModel = koinViewModel(),
    bookshelfViewModel: BookshelfViewModel = koinViewModel(),
    tagGroupRuleViewModel: TagGroupRuleViewModel = koinViewModel()
) {
    val context = LocalContext.current
    val groups by bookshelfViewModel.allGroupsFlow.collectAsState()

    // 两级导航：null + 非内置 = 频道总览；navChannel != null = 该频道下的分类管理；showBuiltin = 内置分组
    var navChannel by remember { mutableStateOf<String?>(null) }
    var showBuiltin by remember { mutableStateOf(false) }
    var editNamePrefix by remember { mutableStateOf("") }

    var editingGroup by remember { mutableStateOf<BookGroup?>(null) }
    var isEditing by remember { mutableStateOf(false) }
    var coverPath by remember(editingGroup) { mutableStateOf(editingGroup?.cover) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    val deletableGroup = editingGroup?.takeIf {
        isEditing && (it.groupId > 0 || it.groupId == Long.MIN_VALUE)
    }

    var editingTagRule by remember { mutableStateOf<io.legado.app.data.entities.TagGroupRule?>(null) }
    var showTagRuleEdit by remember { mutableStateOf(false) }
    var showAiAutoGroup by remember { mutableStateOf(false) }
    var aiAutoGroupSessionKey by rememberSaveable { mutableLongStateOf(0L) }

    var editingGroupTagRule by remember { mutableStateOf<io.legado.app.data.entities.TagGroupRule?>(null) }

    LaunchedEffect(editingGroup) {
        editingGroupTagRule = editingGroup?.let { group ->
            viewModel.getTagGroupRule(group.groupName)
        }
    }

    // 打开面板时：按入口决定落在「一级频道总览」还是某频道的「二级题材」；
    // 同时重新扫描 /sdcard/小说/<频道>/<子文件夹>，新建的子文件夹立即成为题材分类
    LaunchedEffect(show) {
        if (show) {
            editingGroup = null
            isEditing = false
            editNamePrefix = ""
            showBuiltin = false
            navChannel = initialChannel?.takeIf { it in LocalFolderGroups.CHANNELS }
            runCatching { LocalFolderGroups.sync() }
        } else {
            navChannel = null
            showBuiltin = false
            editingGroup = null
            isEditing = false
            editNamePrefix = ""
        }
    }

    val allChannelLabel = remember(groups) {
        groups.firstOrNull { it.groupId == BookGroup.IdAll }?.groupName?.substringBefore('·') ?: "全部"
    }

    // 一级固定为「全部 + 起点 / 番茄 / 刺猬猫 / 飞卢 / 非起点」（「本地」不再作为频道出现）；
    // 全部置顶，其余五个按各自频道根分组的 order 排（可长按拖动调整）。
    val channelEntries: List<ChannelEntry> = remember(groups, allChannelLabel) {
        val nonBuiltin = groups.filter { it.groupId !in BuiltinGroupIds }
        val roots = nonBuiltin.filter { !it.groupName.contains('·') }
        val allRoot = groups.firstOrNull { it.groupId == BookGroup.IdAll }
        val entries = ArrayList<ChannelEntry>()
        entries.add(ChannelEntry(allChannelLabel, allRoot, emptyList(), allRoot?.order ?: Int.MIN_VALUE))
        LocalFolderGroups.CHANNELS
            .mapIndexed { index, name ->
                val root = roots.firstOrNull { it.groupName == name }
                val children = nonBuiltin
                    .filter { it.groupId > 0 && it.groupName.startsWith("$name·") }
                    .sortedBy { it.order }
                ChannelEntry(name, root, children, root?.order ?: (100000 + index))
            }
            .sortedBy { it.order }
            .forEach { entries.add(it) }
        entries
    }
    val builtinGroups = remember(groups) {
        groups.filter { it.groupId in BuiltinGroupIds }.sortedBy { it.order }
    }
    val currentChannel = navChannel?.let { name -> channelEntries.firstOrNull { it.name == name } }

    val layerRows: List<ManageRow> = remember(groups, channelEntries, builtinGroups, showBuiltin, navChannel, allChannelLabel) {
        when {
            showBuiltin -> builtinGroups.map { g ->
                val info = g.getManageName(context)
                ManageRow(
                    key = g.groupId,
                    title = g.groupName.ifBlank { info.suffix.orEmpty() },
                    subtitle = if (g.groupName.isNotBlank()) {
                        listOfNotNull(info.suffix, "内置分组").joinToString(" · ")
                    } else "内置分组",
                    show = g.show,
                    group = g,
                )
            }

            navChannel != null -> (currentChannel?.children ?: emptyList()).map { g ->
                ManageRow(
                    key = g.groupId,
                    title = g.groupName.substringAfter('·', g.groupName),
                    subtitle = g.groupName,
                    show = g.show,
                    group = g,
                )
            }

            else -> channelEntries.map { entry ->
                val root = entry.root
                val isAll = root?.groupId == BookGroup.IdAll || entry.name == allChannelLabel
                if (isAll) {
                    ManageRow(
                        key = root?.groupId ?: "channel:all",
                        title = allChannelLabel,
                        subtitle = "书架汇总入口 · 全部书籍都在这",
                        show = root?.show ?: true,
                        group = root,
                        pinned = true,
                        entersChannel = false,
                    )
                } else {
                    ManageRow(
                        key = root?.groupId ?: "channel:${entry.name}",
                        title = entry.name,
                        subtitle = if (entry.children.isNotEmpty()) {
                            "${entry.children.size} 个分类 · 点进入管理"
                        } else {
                            "还没有分类 · 点进入新建"
                        },
                        show = root?.show ?: true,
                        group = root,
                        pinned = false,
                        entersChannel = true,
                    )
                }
            }
        }
    }

    // 当前层的拖动镜像 + 排序槽位（只换本层占用的 order，不打乱其它层）
    var rowsDisplay by remember { mutableStateOf(layerRows) }
    var rowsSlotOrders by remember {
        mutableStateOf(
            layerRows.filter { it.group != null && !it.pinned }
                .map { it.group!!.order }.sorted()
        )
    }
    val gridState = rememberLazyGridState()
    var rowsDragged by remember { mutableStateOf(false) }
    val gridHaptic = LocalHapticFeedback.current

    fun minRowIndex(cur: List<ManageRow>): Int =
        if (cur.firstOrNull()?.pinned == true) 1 else 0

    val reorderableState = rememberReorderableLazyGridState(gridState) { from, to ->
        val cur = rowsDisplay
        val minIndex = minRowIndex(cur)
        val fromIndex = from.index.coerceAtLeast(minIndex)
        val toIndex = to.index.coerceAtLeast(minIndex)
        if (fromIndex in cur.indices && toIndex in cur.indices && fromIndex != toIndex) {
            rowsDragged = true
            rowsDisplay = cur.toMutableList().apply {
                move(fromIndex, toIndex)
            }
        }
    }

    LaunchedEffect(layerRows) {
        if (!reorderableState.isAnyItemDragging) {
            rowsDisplay = layerRows
            rowsSlotOrders = layerRows
                .filter { it.group != null && !it.pinned }
                .map { it.group!!.order }.sorted()
        }
    }

    fun commitRowsOrder(newRows: List<ManageRow>) {
        var slotIndex = 0
        val updates = newRows.mapNotNull { row ->
            val g = row.group ?: return@mapNotNull null
            if (row.pinned) return@mapNotNull null
            g.copy(order = rowsSlotOrders.getOrElse(slotIndex) { g.order }).also { slotIndex++ }
        }
        if (updates.isNotEmpty()) {
            viewModel.upGroup(*updates.toTypedArray())
        }
    }

    LaunchedEffect(reorderableState.isAnyItemDragging) {
        if (!reorderableState.isAnyItemDragging && rowsDragged) {
            rowsDragged = false
            commitRowsOrder(rowsDisplay)
        }
    }

    // 切层/切频道时回到网格顶部
    LaunchedEffect(showBuiltin, navChannel) {
        if (!isEditing) {
            runCatching { gridState.scrollToItem(0) }
        }
    }

    fun openGroupEditor(group: BookGroup?, prefix: String) {
        editingGroup = group
        editNamePrefix = prefix
        coverPath = group?.cover
        isEditing = true
    }

    val title = when {
        isEditing -> stringResource(R.string.group_edit)
        showBuiltin -> "内置分组"
        navChannel != null -> "$navChannel · 分组管理"
        else -> stringResource(R.string.group_manage)
    }

    AppModalBottomSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        title = title,
        startSheetAction = deletableGroup?.let {
            groupDeleteAction(onRequestDelete = { showDeleteDialog = true })
        },
        endSheetAction = if (!isEditing) {
            SheetAction(
                icon = Icons.Default.Add,
                contentDescription = stringResource(R.string.add),
                menu = buildList {
                    // 新建分类只在某个频道层里出现：会自动在 /sdcard/小说/<频道>/ 下建同名题材文件夹
                    if (navChannel != null) {
                        add(
                            SheetMenuAction(
                                id = "group_add",
                                label = stringResource(R.string.group_add),
                                icon = Icons.Default.Add,
                                onClick = {
                                    openGroupEditor(null, "${navChannel}·")
                                },
                            )
                        )
                    }
                    add(
                        SheetMenuAction(
                            id = "ai_auto_group",
                            label = stringResource(R.string.ai_auto_group),
                            icon = Icons.Default.AutoAwesome,
                            onClick = {
                                aiAutoGroupSessionKey += 1L
                                showAiAutoGroup = true
                            },
                        )
                    )
                    add(
                        SheetMenuAction(
                            id = "tag_group_add_rule",
                            label = stringResource(R.string.tag_group_add_rule),
                            icon = Icons.Default.Add,
                            onClick = {
                                editingTagRule = null
                                showTagRuleEdit = true
                            },
                        )
                    )
                    add(
                        SheetMenuAction(
                            id = "tag_group_sync",
                            label = stringResource(R.string.tag_group_sync),
                            icon = Icons.Default.Sync,
                            onClick = {
                                tagGroupRuleViewModel.onIntent(TagGroupRuleIntent.SyncGroups)
                            },
                        )
                    )
                }.toPersistentList(),
            )
        } else {
            groupResetCoverAction(
                group = editingGroup,
                onCoverPathChange = { coverPath = it },
                viewModel = viewModel
            )
        }
    ) {
        AnimatedContent(
            targetState = isEditing,
            transitionSpec = {
                fadeIn() togetherWith fadeOut() using SizeTransform(clip = false)
            },
            label = "GroupManageState"
        ) { editing ->
            if (editing) {
                GroupEditContent(
                    group = editingGroup,
                    onDismissRequest = {
                        editingGroup = null
                        isEditing = false
                        editNamePrefix = ""
                    },
                    coverPath = coverPath,
                    onCoverPathChange = { coverPath = it },
                    tagGroupRule = editingGroupTagRule,
                    namePrefix = editNamePrefix,
                    onBeforeSave = { shortName ->
                        val channel = editNamePrefix.trimEnd('·')
                        if (channel.isEmpty()) {
                            null
                        } else {
                            val oldShort = editingGroup?.groupName
                                ?.substringAfter('·', "")
                                ?.takeIf { it.isNotBlank() }
                            when {
                                oldShort == null -> {
                                    if (LocalFolderGroups.createCategoryFolder(channel, shortName)) null
                                    else "无法在本地新建「$channel/$shortName」文件夹，请检查存储权限或同名文件"
                                }
                                oldShort == shortName -> null
                                LocalFolderGroups.renameCategoryFolder(channel, oldShort, shortName) -> null
                                else -> "无法把文件夹「$channel/$oldShort」改名为「$shortName」：目标已存在或重命名失败"
                            }
                        }
                    },
                    viewModel = viewModel
                )
            } else {
                Column(Modifier.fillMaxWidth()) {
                    when {
                        showBuiltin -> BuiltinHeader(
                            count = layerRows.size,
                            onBack = { showBuiltin = false }
                        )

                        navChannel != null -> ChannelDetailHeader(
                            channelName = currentChannel?.name ?: navChannel.orEmpty(),
                            childCount = currentChannel?.children?.size ?: 0,
                            root = currentChannel?.root,
                            onBack = { navChannel = null },
                            onToggleRoot = { checked ->
                                currentChannel?.root?.let { viewModel.upGroup(it.copy(show = checked)) }
                            },
                            onCreateChild = {
                                openGroupEditor(null, "${navChannel}·")
                            }
                        )

                        else -> OverviewHeader(
                            channelCount = (layerRows.size - 1).coerceAtLeast(0),
                            builtinCount = builtinGroups.size,
                            onOpenBuiltin = { showBuiltin = true }
                        )
                    }
                    if (rowsDisplay.isEmpty()) {
                        AppText(
                            text = if (navChannel != null) {
                                "「$navChannel」文件夹下还没有子文件夹\n在 /sdcard/小说/$navChannel/ 里新建题材文件夹就会自动出现在这里，也可以点上方「新建分类」"
                            } else "暂无可管理的分组",
                            modifier = Modifier.fillMaxWidth().padding(vertical = 26.dp),
                            style = LegadoTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    } else {
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Adaptive(GroupCardMinWidth),
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(rowsDisplay, key = { _, row -> row.key }) { index, row ->
                                val draggable = !row.pinned && row.group != null && rowsDisplay.size > 1
                                GroupManageGridItem(
                                    state = reorderableState,
                                    key = row.key,
                                    reorderIndex = index,
                                    reorderItemCount = rowsDisplay.size,
                                    draggable = draggable,
                                    showEnterAffordance = row.entersChannel,
                                    onMoveItem = { from, to ->
                                        val cur = rowsDisplay
                                        val minIndex = minRowIndex(cur)
                                        val f = from.coerceAtLeast(minIndex)
                                        val t = to.coerceAtLeast(minIndex)
                                        if (f != t && f in cur.indices && t in cur.indices) {
                                            val moved = cur.toMutableList().apply { move(f, t) }
                                            rowsDisplay = moved
                                            commitRowsOrder(moved)
                                        }
                                    },
                                    title = row.title,
                                    subtitle = row.subtitle,
                                    isEnabled = row.show,
                                    onEnabledChange = { checked ->
                                        row.group?.let { viewModel.upGroup(it.copy(show = checked)) }
                                    },
                                    onClickEdit = {
                                        if (row.entersChannel) {
                                            navChannel = row.title
                                            showBuiltin = false
                                        } else {
                                            openGroupEditor(row.group, editNamePrefixFor(row, navChannel))
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        TagGroupRuleEditSheet(
            show = showTagRuleEdit,
            rule = editingTagRule,
            onDismissRequest = {
                showTagRuleEdit = false
                editingTagRule = null
            },
            onSave = { rule ->
                val isNew = editingTagRule == null
                tagGroupRuleViewModel.onIntent(
                    TagGroupRuleIntent.SaveRule(rule, isNew)
                )
                showTagRuleEdit = false
                editingTagRule = null
            },
            onCopy = { rule ->
                tagGroupRuleViewModel.onIntent(TagGroupRuleIntent.CopyRule(rule))
            },
            onPaste = { tagGroupRuleViewModel.pasteRule() }
        )

        AiAutoGroupSheet(
            show = showAiAutoGroup,
            sessionKey = aiAutoGroupSessionKey,
            onDismissRequest = { showAiAutoGroup = false }
        )
    }

    GroupDeleteConfirmDialog(
        show = showDeleteDialog,
        group = deletableGroup,
        onDismiss = { showDeleteDialog = false },
        onDeleted = {
            editingGroup = null
            isEditing = false
            editNamePrefix = ""
        },
        onBeforeDelete = { g ->
            // 文件夹驱动的题材分类：删除只移出书架分类并记忽略，不删本地文件夹，下次同步不再自动建回
            if (g.groupName.contains('·')) {
                val ch = g.groupName.substringBefore('·')
                if (ch in LocalFolderGroups.CHANNELS) {
                    LocalFolderGroups.ignoreCategory(ch, g.groupName.substringAfter('·'))
                }
            }
        },
        viewModel = viewModel,
    )
}

/** 编辑某个分组时，只有位于频道页且名称带「频道·」前缀的分组才把前缀作为只读前缀显示。 */
private fun editNamePrefixFor(row: ManageRow, navChannel: String?): String {
    val name = row.group?.groupName.orEmpty()
    return if (navChannel != null && name.startsWith("$navChannel·")) "$navChannel·" else ""
}

@Composable
private fun OverviewHeader(
    channelCount: Int,
    builtinCount: Int,
    onOpenBuiltin: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText(
                    text = "共 $channelCount 个频道",
                    style = LegadoTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.padding(horizontal = 3.dp))
                AppText(
                    text = "· 点频道进入管理该频道的分类",
                    style = LegadoTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AppText(
                text = "自动识别本地文件夹：/sdcard/小说/<频道>/<题材> · 长按卡片可拖动排序",
                style = LegadoTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(
            onClick = onOpenBuiltin,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText(
                    text = "内置分组",
                    style = LegadoTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.padding(horizontal = 3.dp))
                AppText(
                    text = "在读 / 未读 / 已读 / 小说 / 漫画 / 视频 等 $builtinCount 个",
                    style = LegadoTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AppText(
                    text = "管理 ›",
                    style = LegadoTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun ChannelDetailHeader(
    channelName: String,
    childCount: Int,
    root: BookGroup?,
    onBack: () -> Unit,
    onToggleRoot: (Boolean) -> Unit,
    onCreateChild: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(bottom = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.36f))
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                onClick = onBack,
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                AppText(
                    text = "‹ 全部频道",
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    style = LegadoTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.padding(horizontal = 4.dp))
            AppText(
                text = channelName,
                style = LegadoTheme.typography.titleSmall,
                fontWeight = FontWeight.Black,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AppText(
                text = "$childCount 个分类",
                style = LegadoTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.padding(vertical = 3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppText(
                text = "自动识别 /sdcard/小说/$channelName 下的子文件夹 · 长按拖动排序 · 点卡片可改名",
                style = LegadoTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (root != null) {
                AppText(
                    text = if (root.show) "频道显示" else "频道隐藏",
                    style = LegadoTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.padding(horizontal = 2.dp))
                TinySwitch(checked = root.show, onCheckedChange = onToggleRoot)
            }
        }
        Spacer(Modifier.padding(vertical = 3.dp))
        Surface(
            onClick = onCreateChild,
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            AppText(
                text = "＋ 新建「$channelName·…」分类",
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                style = LegadoTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun BuiltinHeader(count: Int, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.36f))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            onClick = onBack,
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            AppText(
                text = "‹ 全部频道",
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                style = LegadoTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.padding(horizontal = 4.dp))
        Column(Modifier.weight(1f)) {
            AppText(
                text = "内置分组 · $count 个",
                style = LegadoTheme.typography.titleSmall,
                fontWeight = FontWeight.Black,
            )
            AppText(
                text = "自动归属的系统分组 · 可拖动排序与开关显隐",
                style = LegadoTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LazyGridItemScope.GroupManageGridItem(
    state: ReorderableLazyGridState,
    key: Any,
    title: String,
    subtitle: String?,
    isEnabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onClickEdit: () -> Unit,
    reorderIndex: Int,
    reorderItemCount: Int,
    draggable: Boolean,
    showEnterAffordance: Boolean,
    onMoveItem: (from: Int, to: Int) -> Unit
) {
    val hapticFeedback = LocalHapticFeedback.current
    ReorderableItem(state = state, key = key) { isDragging ->
        val elevation by animateDpAsState(
            targetValue = if (isDragging) 8.dp else 0.dp,
            label = "DragElevation"
        )
        GlassCard(
            cornerRadius = 12.dp,
            containerColor = LegadoTheme.colorScheme.onSheetContent,
            elevation = elevation,
            modifier = Modifier
                .reorderAccessibility(
                    index = reorderIndex,
                    itemCount = reorderItemCount,
                    onMove = onMoveItem
                )
                .zIndex(if (isDragging) 1f else 0f)
                .then(
                    if (draggable) {
                        Modifier.longPressDraggableHandle(
                            onDragStarted = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            },
                            onDragStopped = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
                            }
                        )
                    } else Modifier
                )
                .animateItem()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primary,
                                    MaterialTheme.colorScheme.tertiary,
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        text = title.take(1).ifBlank { "#" },
                        color = Color.White,
                        fontWeight = FontWeight.Black,
                        fontSize = 15.sp,
                    )
                }
                Spacer(Modifier.padding(horizontal = 4.dp))
                Column(Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.clickable(onClick = onClickEdit),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        AppText(
                            text = title,
                            style = LegadoTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (showEnterAffordance) {
                            AppText(
                                text = "进入 ›",
                                style = LegadoTheme.typography.bodySmall,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            AppIcon(
                                modifier = Modifier.size(12.dp),
                                imageVector = AppIcons.Edit,
                                contentDescription = stringResource(R.string.edit),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (!subtitle.isNullOrBlank()) {
                        AppText(
                            text = subtitle,
                            style = LegadoTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TinySwitch(
                        checked = isEnabled,
                        onCheckedChange = onEnabledChange
                    )
                    AppText(
                        text = if (isEnabled) "显示" else "隐藏",
                        style = LegadoTheme.typography.bodySmall,
                        fontSize = 9.sp,
                        color = if (isEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.padding(horizontal = 2.dp))
                if (draggable) {
                    Icon(
                        imageVector = Icons.Default.DragHandle,
                        contentDescription = "长按拖动排序",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Spacer(Modifier.size(18.dp))
                }
            }

        }
    }
}
