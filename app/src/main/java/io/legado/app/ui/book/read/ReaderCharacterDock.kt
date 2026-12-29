package io.legado.app.ui.book.read

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.legado.app.R
import io.legado.app.data.entities.BookCharacterProfile
import io.legado.app.domain.gateway.AiImageGateway
import io.legado.app.domain.gateway.AiProfileGateway
import io.legado.app.domain.gateway.BookKnowledgeGateway
import io.legado.app.domain.model.AiCapability
import io.legado.app.domain.model.AiImageModels
import io.legado.app.domain.model.AiImageRequest
import io.legado.app.domain.usecase.IdentifyBookCharactersUseCase
import io.legado.app.ui.book.knowledge.BookCharacterDetailScreen
import io.legado.app.ui.book.knowledge.BookCharacterDetailViewModel
import io.legado.app.ui.book.knowledge.CharacterAvatarCrop
import io.legado.app.ui.book.knowledge.CharacterAvatarCropDialog
import io.legado.app.ui.book.knowledge.CharacterAvatarSourceSheet
import io.legado.app.ui.book.knowledge.CharacterDetailIntent
import io.legado.app.ui.book.knowledge.deleteCharacterAvatar
import io.legado.app.ui.book.knowledge.saveCharacterAvatar
import io.legado.app.ui.main.MainIntent
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.alert.AppAlertDialog
import io.legado.app.ui.widget.components.text.AppText
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import java.io.File
import kotlin.math.max

private val ROLE_ORDER = mapOf(
    BookCharacterProfile.ROLE_MALE_LEAD to 0,
    BookCharacterProfile.ROLE_FEMALE_LEAD to 1,
    BookCharacterProfile.ROLE_MALE_SUPPORTING to 2,
    BookCharacterProfile.ROLE_FEMALE_SUPPORTING to 3,
)

private data class ReaderCharacterDetailTarget(val id: String?)

private fun BookCharacterProfile.tagsText(): String =
    GSON.fromJsonArray<String>(tagsJson).getOrNull().orEmpty()
        .map(String::trim)
        .filter(String::isNotBlank)
        .joinToString(" | ")

private fun roleNameOf(role: String): String = when (role) {
    BookCharacterProfile.ROLE_MALE_LEAD -> "男主"
    BookCharacterProfile.ROLE_FEMALE_LEAD -> "女主"
    BookCharacterProfile.ROLE_MALE_SUPPORTING -> "男配"
    BookCharacterProfile.ROLE_FEMALE_SUPPORTING -> "女配"
    else -> ""
}

/**
 * 阅读页常驻角色卡：底部一个小胶囊「角色 N」，点开是一排横滑角色卡
 * （头像 / 名字 / 男主女主定位 / 标签行）；点卡片看详情，头像上的相机按钮换图。
 * 没有档案时可直接触发 AI 识别本书人物。
 */
@Composable
fun ReaderCharacterDock(
    bookUrl: String,
    modifier: Modifier = Modifier,
    /** true = 作为阅读菜单里的弹层打开（不显示常驻胶囊，整块角色卡贴在底部并带半透明遮罩）。 */
    sheetMode: Boolean = false,
    onDismissSheet: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val knowledgeGateway: BookKnowledgeGateway = koinInject()
    val identifyUseCase: IdentifyBookCharactersUseCase = koinInject()
    val aiProfileGateway: AiProfileGateway = koinInject()
    val aiImageGateway: AiImageGateway = koinInject()

    var profiles by remember(bookUrl) { mutableStateOf<List<BookCharacterProfile>>(emptyList()) }
    var loaded by remember(bookUrl) { mutableStateOf(false) }
    var reloadKey by remember(bookUrl) { mutableIntStateOf(0) }
    var expanded by rememberSaveable(bookUrl) { mutableStateOf(sheetMode) }
    var identifying by remember(bookUrl) { mutableStateOf(false) }
    var generatingFor by remember(bookUrl) { mutableStateOf<String?>(null) }

    var avatarSheetFor by remember { mutableStateOf<String?>(null) }
    var avatarActionTarget by remember { mutableStateOf<BookCharacterProfile?>(null) }
    var pendingAvatarUri by remember { mutableStateOf<Uri?>(null) }
    var detailTarget by remember { mutableStateOf<ReaderCharacterDetailTarget?>(null) }
    var showNoAiDialog by remember { mutableStateOf(false) }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        pendingAvatarUri = uri
    }

    LaunchedEffect(bookUrl, reloadKey) {
        profiles = withContext(Dispatchers.IO) {
            runCatching { knowledgeGateway.getCharacterProfiles(bookUrl, limit = 60) }
                .getOrDefault(emptyList())
        }
        loaded = true
    }

    val sorted = remember(profiles) {
        profiles.sortedWith(compareBy({ ROLE_ORDER[it.role] ?: 99 }, { -it.updatedAt }))
    }

    fun applyAvatar(profile: BookCharacterProfile, newUri: String) {
        scope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    knowledgeGateway.upsertCharacterProfile(
                        profile.copy(
                            avatarUri = newUri,
                            updatedAt = System.currentTimeMillis(),
                        )
                    )
                }
            }.isSuccess
            if (ok) {
                deleteCharacterAvatar(context, profile.avatarUri)
                reloadKey++
            } else {
                context.toastOnUi("保存头像失败")
            }
        }
    }

    fun runAiGenerate(profile: BookCharacterProfile) {
        if (generatingFor != null) return
        generatingFor = profile.id
        scope.launch {
            val result = runCatching {
                val model = aiProfileGateway.observeModels().first()
                    .filter { it.enabled }
                    .firstOrNull { model ->
                        AiCapability.IMAGE_GENERATION in AiImageModels.capabilities(
                            model.modelId, model.capabilities
                        )
                    } ?: error("请先在 AI 设置里添加支持生图的模型")
                val config = aiProfileGateway.getModelConfig(model.id)
                    ?: error("生图模型配置不可用")
                val tags = profile.tagsText()
                val role = roleNameOf(profile.role)
                val prompt = buildString {
                    append("小说角色头像，姓名：${profile.name}")
                    if (role.isNotBlank()) append("，定位：$role")
                    if (profile.personality.isNotBlank()) {
                        append("，性格：${profile.personality}")
                    }
                    if (profile.summary.isNotBlank()) {
                        append("，人物设定：${profile.summary}")
                    }
                    if (tags.isNotBlank()) append("，标签：$tags")
                    append("。单人胸像特写，正方形构图，干净背景，五官清晰，光线柔和，高质量人物肖像，不要文字，不要水印。")
                }
                val image = aiImageGateway.generate(AiImageRequest(model = config, prompt = prompt))
                val temp = File(context.cacheDir, "char_avatar_${System.currentTimeMillis()}.img")
                try {
                    withContext(Dispatchers.IO) {
                        temp.writeBytes(image.bytes)
                        saveCharacterAvatar(
                            context,
                            Uri.fromFile(temp),
                            CharacterAvatarCrop(
                                zoom = 1f,
                                offsetX = 0f,
                                offsetY = 0f,
                                viewportSize = 1f,
                            ),
                            512,
                        )
                    }
                } finally {
                    temp.delete()
                }
            }
            generatingFor = null
            result.onSuccess { newUri -> applyAvatar(profile, newUri) }
                .onFailure { context.toastOnUi(it.localizedMessage ?: "AI 生成头像失败") }
        }
    }

    fun runIdentify() {
        if (identifying) return
        identifying = true
        scope.launch {
            val result = runCatching {
                val candidates = withContext(Dispatchers.IO) { identifyUseCase.identify(bookUrl) }
                withContext(Dispatchers.IO) { identifyUseCase.save(bookUrl, candidates) }
                candidates.size
            }
            identifying = false
            result.onSuccess { count ->
                reloadKey++
                if (count == 0) {
                    context.toastOnUi("没有识别到角色")
                } else {
                    context.toastOnUi("已识别 $count 个角色")
                }
            }.onFailure {
                val msg = it.localizedMessage.orEmpty()
                if (msg.contains("No AI model configured", ignoreCase = true)) {
                    showNoAiDialog = true
                } else {
                    context.toastOnUi(msg.ifBlank { "AI 识别失败" })
                }
            }
        }
    }

    if (sheetMode) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f))
                .clickable { onDismissSheet?.invoke() }
        )
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        if (!expanded && !sheetMode) {
            Surface(
                onClick = { expanded = true },
                modifier = Modifier.align(Alignment.BottomStart),
                shape = RoundedCornerShape(999.dp),
                color = LegadoTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                shadowElevation = 3.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Groups,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = LegadoTheme.colorScheme.primary,
                    )
                    AppText(
                        text = if (sorted.isEmpty()) "角色" else "角色 ${sorted.size}",
                        style = LegadoTheme.typography.labelMedium,
                        color = LegadoTheme.colorScheme.onSurface,
                    )
                }
            }
        } else {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    // 面板空白处也要吃掉点击，否则会漏到正文的「轻触切换菜单」区域，把面板关掉
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                shape = RoundedCornerShape(20.dp),
                color = LegadoTheme.colorScheme.surfaceContainerLow,
                shadowElevation = 8.dp,
            ) {
                Column(modifier = Modifier.padding(top = 8.dp, bottom = 10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AppText(
                            text = "角色卡",
                            style = LegadoTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = LegadoTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (identifying) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                            AppText(
                                text = "识别中…",
                                style = LegadoTheme.typography.labelSmall,
                                color = LegadoTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            DockActionPill(text = "AI 识别", onClick = ::runIdentify)
                            DockActionPill(
                                text = "＋ 新建",
                                onClick = { detailTarget = ReaderCharacterDetailTarget(null) },
                            )
                        }
                        DockActionPill(
                            text = "收起",
                            onClick = {
                                if (sheetMode) onDismissSheet?.invoke() else expanded = false
                            },
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    when {
                        !loaded -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(96.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                        }

                        sorted.isEmpty() -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                AppText(
                                    text = "还没有角色档案：让 AI 识别本书人物，或手动新建一个。",
                                    style = LegadoTheme.typography.labelMedium,
                                    color = LegadoTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Surface(
                                    onClick = ::runIdentify,
                                    shape = RoundedCornerShape(999.dp),
                                    color = LegadoTheme.colorScheme.primaryContainer,
                                ) {
                                    AppText(
                                        text = "AI 识别本书角色",
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                        style = LegadoTheme.typography.labelMedium,
                                        color = LegadoTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                            }
                        }

                        else -> {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(sorted, key = { it.id }) { profile ->
                                    ReaderCharacterCard(
                                        profile = profile,
                                        avatarBusy = generatingFor == profile.id,
                                        onClick = {
                                            detailTarget = ReaderCharacterDetailTarget(profile.id)
                                        },
                                        onChangeAvatar = { avatarSheetFor = profile.id },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNoAiDialog) {
        AppAlertDialog(
            show = true,
            onDismissRequest = { showNoAiDialog = false },
            title = "还没配置 AI 模型",
            text = "AI 识别需要先在「设置 → AI」里添加模型提供商和文本模型（比如 OpenAI 兼容接口）。",
            confirmText = "去 AI 设置",
            onConfirm = {
                showNoAiDialog = false
                context.startActivity(MainIntent.createAiSettingsIntent(context))
            },
            dismissText = "取消",
            onDismiss = { showNoAiDialog = false },
        )
    }

    val sheetProfile = sorted.firstOrNull { it.id == avatarSheetFor }
    if (sheetProfile != null) {
        CharacterAvatarSourceSheet(
            show = true,
            onDismissRequest = { avatarSheetFor = null },
            onPickLocal = {
                avatarSheetFor = null
                avatarActionTarget = sheetProfile
                imagePicker.launch(arrayOf("image/*"))
            },
            onUrl = { url ->
                avatarSheetFor = null
                applyAvatar(sheetProfile, url)
            },
            hasAvatar = !sheetProfile.avatarUri.isNullOrBlank(),
            onEditAvatar = {
                avatarSheetFor = null
                avatarActionTarget = sheetProfile
                pendingAvatarUri = sheetProfile.avatarUri?.let(Uri::parse)
            },
            onAiGenerate = {
                avatarSheetFor = null
                runAiGenerate(sheetProfile)
            },
            searchName = sheetProfile.name,
            searchTags = sheetProfile.characterTags() + sheetProfile.characterTraits(),
            onPickSearchImage = { uri ->
                avatarSheetFor = null
                avatarActionTarget = sheetProfile
                pendingAvatarUri = Uri.parse(uri)
            },
        )
    }
    CharacterAvatarCropDialog(
        sourceUri = pendingAvatarUri,
        onDismissRequest = {
            pendingAvatarUri = null
            avatarActionTarget = null
        },
        onConfirm = { crop ->
            val source = pendingAvatarUri ?: return@CharacterAvatarCropDialog
            val target = avatarActionTarget ?: return@CharacterAvatarCropDialog
            pendingAvatarUri = null
            avatarActionTarget = null
            scope.launch {
                val saved = runCatching {
                    withContext(Dispatchers.IO) {
                        saveCharacterAvatar(context, source, crop, 512)
                    }
                }.getOrNull()
                if (saved != null) {
                    applyAvatar(target, saved)
                } else {
                    context.toastOnUi("保存头像失败")
                }
            }
        },
    )

    val detail = detailTarget
    if (detail != null) {
        ReaderCharacterDetailDialog(
            bookUrl = bookUrl,
            characterId = detail.id,
            onClose = {
                detailTarget = null
                reloadKey++
            },
        )
    }
}

@Composable
private fun DockActionPill(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = LegadoTheme.colorScheme.surfaceContainerHigh,
    ) {
        AppText(
            text = text,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            style = LegadoTheme.typography.labelSmall,
            color = LegadoTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ReaderCharacterCard(
    profile: BookCharacterProfile,
    avatarBusy: Boolean,
    onClick: () -> Unit,
    onChangeAvatar: () -> Unit,
) {
    val tags = remember(profile.tagsJson) { profile.tagsText() }
    var avatarFailed by remember(profile.avatarUri) { mutableStateOf(false) }
    val roleLabel = when (profile.role) {
        BookCharacterProfile.ROLE_MALE_LEAD -> stringResource(R.string.role_male_lead)
        BookCharacterProfile.ROLE_FEMALE_LEAD -> stringResource(R.string.role_female_lead)
        BookCharacterProfile.ROLE_MALE_SUPPORTING -> stringResource(R.string.role_male_supporting)
        BookCharacterProfile.ROLE_FEMALE_SUPPORTING -> stringResource(R.string.role_female_supporting)
        else -> ""
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.width(176.dp),
        shape = RoundedCornerShape(16.dp),
        color = LegadoTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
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
                            modifier = Modifier.size(20.dp),
                            tint = LegadoTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (avatarBusy) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.35f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                        }
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    AppText(
                        text = profile.name,
                        style = LegadoTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = LegadoTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (roleLabel.isNotBlank()) {
                        AppText(
                            text = roleLabel,
                            style = LegadoTheme.typography.labelSmall,
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                Surface(
                    onClick = onChangeAvatar,
                    shape = CircleShape,
                    color = LegadoTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Icon(
                        imageVector = Icons.Default.PhotoCamera,
                        contentDescription = "换图",
                        modifier = Modifier
                            .padding(6.dp)
                            .size(16.dp),
                        tint = LegadoTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (tags.isNotBlank()) {
                AppText(
                    text = tags,
                    style = LegadoTheme.typography.labelSmall,
                    color = LegadoTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun ReaderCharacterDetailDialog(
    bookUrl: String,
    characterId: String?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val viewModel: BookCharacterDetailViewModel = koinViewModel(
        key = "ReaderCharacterDetail:$bookUrl:${characterId.orEmpty()}",
        parameters = { parametersOf(bookUrl, characterId) },
    )
    val state = viewModel.uiState.collectAsStateWithLifecycle().value
    var pendingAvatarUri by remember { mutableStateOf<String?>(null) }
    var showAvatarSource by remember { mutableStateOf(false) }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        pendingAvatarUri = uri?.toString()
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LegadoTheme.colorScheme.background)
        ) {
            BookCharacterDetailScreen(
                state = state,
                onIntent = viewModel::onIntent,
                effects = viewModel.effects,
                onBack = onClose,
                onPickAvatar = { showAvatarSource = true },
            )
        }
    }
    CharacterAvatarSourceSheet(
        show = showAvatarSource,
        onDismissRequest = { showAvatarSource = false },
        onPickLocal = {
            showAvatarSource = false
            imagePicker.launch(arrayOf("image/*"))
        },
        onUrl = { url ->
            showAvatarSource = false
            viewModel.onIntent(CharacterDetailIntent.SetAvatarUri(url))
        },
        hasAvatar = state.avatarUri.isNotBlank(),
        onEditAvatar = {
            showAvatarSource = false
            pendingAvatarUri = state.avatarUri
        },
        searchName = state.name,
        searchTags = state.tags + state.traits,
        onPickSearchImage = { uri ->
            showAvatarSource = false
            pendingAvatarUri = uri
        },
    )
    CharacterAvatarCropDialog(
        sourceUri = pendingAvatarUri?.let(Uri::parse),
        onDismissRequest = { pendingAvatarUri = null },
        onConfirm = { crop ->
            val sourceUri = pendingAvatarUri?.let(Uri::parse)
                ?: return@CharacterAvatarCropDialog
            pendingAvatarUri = null
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        saveCharacterAvatar(context, sourceUri, crop)
                    }
                }.onSuccess { avatarUri ->
                    deleteCharacterAvatar(context, state.avatarUri)
                    viewModel.onIntent(CharacterDetailIntent.SetAvatarUri(avatarUri))
                }.onFailure {
                    context.toastOnUi(it.localizedMessage ?: "保存头像失败")
                }
            }
        },
    )
}
