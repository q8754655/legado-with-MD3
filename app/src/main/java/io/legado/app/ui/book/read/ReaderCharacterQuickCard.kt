package io.legado.app.ui.book.read

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import io.legado.app.data.entities.BookCharacterProfile
import io.legado.app.domain.gateway.BookKnowledgeGateway
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.button.series.SmallTonalButton
import io.legado.app.ui.widget.components.text.AppText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/**
 * 正文里点人名（或选中文字点「角色卡」）弹出的角色小卡：
 * 头像 / 名字 / 定位 / 别名 / 标签 / 性格 / 简介，底部可打开全部角色或完整档案。
 */
@Composable
internal fun ReaderCharacterQuickCard(
    bookUrl: String,
    cardKey: String,
    displayName: String,
    onDismiss: () -> Unit,
    onOpenAll: () -> Unit,
) {
    val gateway: BookKnowledgeGateway = koinInject()
    var profile by remember(bookUrl, cardKey) { mutableStateOf<BookCharacterProfile?>(null) }
    var loaded by remember(bookUrl, cardKey) { mutableStateOf(false) }
    var reloadKey by remember(bookUrl, cardKey) { mutableIntStateOf(0) }
    var showDetail by remember(bookUrl, cardKey) { mutableStateOf(false) }

    LaunchedEffect(bookUrl, cardKey, displayName, reloadKey) {
        profile = withContext(Dispatchers.IO) {
            runCatching { gateway.getCharacterProfile(bookUrl, cardKey) }.getOrNull()
                ?: displayName.takeIf { it.isNotBlank() }?.let { name ->
                    runCatching { gateway.getCharacterProfile(bookUrl, name) }.getOrNull()
                }
        }
        loaded = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 380.dp)
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                shape = RoundedCornerShape(24.dp),
                color = LegadoTheme.colorScheme.surfaceContainerLow,
                shadowElevation = 10.dp,
            ) {
                when {
                    !loaded -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }

                    profile == null -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AppText(
                            text = if (displayName.isNotBlank()) "没有找到「$displayName」的角色档案" else "没有找到对应的角色档案",
                            style = LegadoTheme.typography.bodyMedium,
                            color = LegadoTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        AppText(
                            text = "可以先在角色卡里 AI 识别本书人物，或手动新建一个。",
                            style = LegadoTheme.typography.labelSmall,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallTonalButton(onClick = onDismiss, text = "关闭")
                            SmallTonalButton(
                                onClick = {
                                    onDismiss()
                                    onOpenAll()
                                },
                                text = "打开角色卡",
                            )
                        }
                    }

                    else -> {
                        val p = profile!!
                        val tags = remember(p.tagsJson) { p.characterTags() }
                        val traits = remember(p.traitsJson) { p.characterTraits() }
                        val aliases = remember(p.aliasesJson) { p.characterAliases() }
                        val roleText = p.roleLabelRes()?.let { stringResource(it) }.orEmpty()
                        CharacterCardContent(
                            profile = p,
                            roleText = roleText,
                            aliases = aliases,
                            tags = tags,
                            traits = traits,
                            onDismiss = onDismiss,
                            onOpenAll = onOpenAll,
                            onOpenDetail = { showDetail = true },
                        )
                    }
                }
            }
        }
    }

    val shown = profile
    if (showDetail && shown != null) {
        ReaderCharacterDetailDialog(
            bookUrl = bookUrl,
            characterId = shown.id,
            onClose = {
                showDetail = false
                reloadKey++
            },
        )
    }
}

@Composable
private fun CharacterCardContent(
    profile: BookCharacterProfile,
    roleText: String,
    aliases: List<String>,
    tags: List<String>,
    traits: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onOpenAll: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    var avatarFailed by remember(profile.avatarUri) { mutableStateOf(false) }
    Column(
        modifier = Modifier.padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(LegadoTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (!profile.avatarUri.isNullOrBlank() && !avatarFailed) {
                    AsyncImage(
                        model = profile.avatarUri,
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop,
                        onError = { avatarFailed = true },
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Person,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                        tint = LegadoTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                AppText(
                    text = profile.name,
                    style = LegadoTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = LegadoTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = buildList {
                    if (roleText.isNotBlank()) add(roleText)
                    if (aliases.isNotEmpty()) add("又名 " + aliases.take(3).joinToString(" / "))
                }.joinToString(" · ")
                if (sub.isNotBlank()) {
                    AppText(
                        text = sub,
                        style = LegadoTheme.typography.labelSmall,
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Surface(
                onClick = onDismiss,
                shape = CircleShape,
                color = LegadoTheme.colorScheme.surfaceContainerHighest,
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "关闭",
                    modifier = Modifier
                        .padding(6.dp)
                        .size(18.dp),
                    tint = LegadoTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (traits.isNotEmpty()) {
            // 角色属性行：标签之上单独一行，只读展示（编辑在完整档案里）。
            AppText(
                text = "属性：" + traits.take(5).joinToString(" · "),
                style = LegadoTheme.typography.labelMedium,
                color = LegadoTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (tags.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                tags.take(4).forEach { tag ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = LegadoTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        AppText(
                            text = tag,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            style = LegadoTheme.typography.labelSmall,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        if (profile.personality.isNotBlank()) {
            AppText(
                text = "性格：${profile.personality}",
                style = LegadoTheme.typography.bodySmall,
                color = LegadoTheme.colorScheme.onSurface,
            )
        }
        if (profile.summary.isNotBlank()) {
            AppText(
                text = profile.summary,
                style = LegadoTheme.typography.bodySmall,
                color = LegadoTheme.colorScheme.onSurfaceVariant,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            SmallTonalButton(onClick = onOpenAll, text = "全部角色")
            SmallTonalButton(onClick = onOpenDetail, text = "完整档案")
        }
    }
}
