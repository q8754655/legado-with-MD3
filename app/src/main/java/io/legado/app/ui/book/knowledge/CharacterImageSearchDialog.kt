package io.legado.app.ui.book.knowledge

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import io.legado.app.domain.usecase.CharacterImageHit
import io.legado.app.domain.usecase.CharacterImageSearchUseCase
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.AppTextFieldSurface
import io.legado.app.ui.widget.components.button.series.SmallTonalButton
import io.legado.app.ui.widget.components.icon.AppIcons
import io.legado.app.ui.widget.components.progressIndicator.AppCircularProgressIndicator
import io.legado.app.ui.widget.components.text.AppText
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.io.File

/**
 * 换图 → 搜图：输入关键词（默认角色名，可改成「角色名 + 演员」等），九宫格展示图片，
 * 点选后把原图下载到缓存再交给裁剪弹窗，最后由各调用点走原来的保存流程。
 */
@Composable
fun CharacterImageSearchDialog(
    show: Boolean,
    initialQuery: String,
    initialTags: List<String> = emptyList(),
    onDismissRequest: () -> Unit,
    onPickImage: (String) -> Unit,
) {
    if (!show) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val searchUseCase: CharacterImageSearchUseCase = koinInject()

    val defaultQuery = remember(initialQuery, initialTags) {
        buildCharacterImageDefaultQuery(initialQuery, initialTags)
    }
    var query by remember(initialQuery, initialTags) { mutableStateOf(defaultQuery) }
    var hits by remember { mutableStateOf<List<CharacterImageHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var downloadingUrl by remember { mutableStateOf<String?>(null) }
    var trigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(trigger) {
        val q = query.trim()
        if (q.isEmpty()) {
            searching = false
            searched = false
            hits = emptyList()
            error = null
            return@LaunchedEffect
        }
        searching = true
        error = null
        try {
            val list = searchUseCase.search(q)
            hits = list
            if (list.isEmpty()) error = "没有搜到相关图片，换个关键词试试"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            hits = emptyList()
            error = e.localizedMessage ?: "搜图失败，请检查网络后重试"
        } finally {
            searching = false
            searched = true
        }
    }

    fun pick(hit: CharacterImageHit) {
        if (downloadingUrl != null) return
        downloadingUrl = hit.imageUrl
        scope.launch {
            val result = runCatching {
                searchUseCase.download(
                    url = hit.imageUrl,
                    referer = hit.sourcePageUrl.takeIf { it.isNotBlank() },
                    destDir = File(context.cacheDir, "character_image_search"),
                )
            }
            downloadingUrl = null
            result.onSuccess { localUri -> onPickImage(localUri) }
                .onFailure {
                    context.toastOnUi(it.localizedMessage ?: "图片下载失败，换一张试试")
                }
        }
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LegadoTheme.colorScheme.background),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SmallTonalButton(
                        onClick = onDismissRequest,
                        icon = AppIcons.Back,
                        contentDescription = "返回",
                    )
                    AppTextFieldSurface(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.weight(1f),
                        placeholderText = "角色名 / 演员关键词",
                        singleLine = true,
                        maxLines = 1,
                    )
                    SmallTonalButton(
                        onClick = {
                            if (query.isNotBlank()) trigger++
                        },
                        enabled = query.isNotBlank() && !searching,
                        text = if (searching) "搜索中" else "搜索",
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    when {
                        searching && hits.isEmpty() -> {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                AppCircularProgressIndicator(modifier = Modifier.size(28.dp))
                                AppText(
                                    text = "正在搜图…",
                                    style = LegadoTheme.typography.bodyMedium,
                                    color = LegadoTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        hits.isNotEmpty() -> {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(hits, key = { it.imageUrl }) { hit ->
                                    ImageHitCell(
                                        hit = hit,
                                        downloading = downloadingUrl == hit.imageUrl,
                                        enabled = downloadingUrl == null,
                                        onClick = { pick(hit) },
                                    )
                                }
                            }
                        }

                        else -> {
                            Column(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                AppText(
                                    text = error ?: "输入关键词开始搜图",
                                    style = LegadoTheme.typography.bodyMedium,
                                    color = LegadoTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                if (searched && query.isNotBlank() && !searching) {
                                    SmallTonalButton(
                                        onClick = { trigger++ },
                                        text = "重新搜索",
                                    )
                                }
                            }
                        }
                    }
                }

                AppText(
                    text = "点选图片后可拖动 / 双指缩放调整取景；图片来自网络",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    style = LegadoTheme.typography.labelSmall,
                    color = LegadoTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun ImageHitCell(
    hit: CharacterImageHit,
    downloading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(LegadoTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = hit.thumbnailUrl,
            contentDescription = hit.title.ifBlank { null },
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        if (downloading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) {
                AppCircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.dp,
                )
            }
        }
    }
}

/**
 * 搜图默认关键词：**只限明星/演员真人**（用户 2027-01-02 定：搜图只找明星）。
 * 有角色标签/属性时拼上最有辨识度的前两个词（「韩立 剑修 冷峻 明星」），
 * 没有时用「角色名 明星 写真」。末尾统一带「明星」限定，避免搜到动漫插画/路人照。
 * 用户仍可在输入框里手动改。
 */
internal fun buildCharacterImageDefaultQuery(name: String, tags: List<String>): String {
    val n = name.trim()
    if (n.isEmpty()) return ""
    val words = tags.asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != n && it.length in 2..8 }
        .filterNot { it in IMAGE_SEARCH_STOP_TAGS }
        .distinct()
        .take(2)
        .toList()
    return if (words.isNotEmpty()) "$n ${words.joinToString(" ")} 明星" else "$n 明星 写真"
}

private val IMAGE_SEARCH_STOP_TAGS = setOf(
    "男主", "女主", "男配", "女配", "主角", "配角", "龙套", "路人", "未知", "重要配角",
    "男性", "女性", "男", "女",
)
