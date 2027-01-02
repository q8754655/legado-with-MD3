package io.legado.app.ui.book.archive

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import io.legado.app.domain.gateway.AiImageGateway
import io.legado.app.domain.gateway.AiProfileGateway
import io.legado.app.domain.model.AiCapability
import io.legado.app.domain.model.AiImageModels
import io.legado.app.domain.model.AiImageRequest
import io.legado.app.domain.model.ArchiveCharacter
import io.legado.app.domain.model.ArchiveEvent
import io.legado.app.domain.model.ArchiveRelation
import io.legado.app.domain.model.ArchiveStage
import io.legado.app.domain.model.ItemState
import io.legado.app.domain.model.RelChange
import io.legado.app.domain.model.StageState
import io.legado.app.domain.model.TechState
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File

/**
 * 弹窗卡片（全量泛化：物品 / 功法本事 / 境界地位 / 事件 / 关系共用同一张 T2 玻璃卡）。
 * 颜色由当前角色卡的颜色（hue/sat/light）驱动，品阶色只留在物品图标、副标题与槽位框。
 */
internal data class GlassCard(
    val kind: String,
    val title: String,
    val subtitle: String = "",
    val glyph: GlyphKind? = null,
    val seal: String = "",
    val grade: String = "",
    val lines: List<Pair<String, String>> = emptyList(),
    val fx: String = "",
    val body: String = "",
    val quote: String = "",
    val footer: String = "",
    val chapter: Int = 0,
    val artKey: String = "",
    val artPrompt: String = "",
    /** 物品变动沿革（同名物品跨阶段/跨持有者合并后的版本历史），每行一条 */
    val history: List<String> = emptyList(),
)

internal fun artKeyOf(name: String): String = MD5Utils.md5Encode("art|$name")

internal fun itemArtPrompt(item: ItemState): String = buildString {
    append("游戏物品图标，物品名：").append(item.name)
    if (item.kind.isNotBlank()) append("，类型：").append(item.kind)
    val g = item.grade.ifBlank { gradeStyleOf(item).name }
    append("，品阶：").append(g)
    if (item.detail.isNotBlank()) append("，设定：").append(item.detail.take(60))
    append("。单个物品居中，正方形构图，深色纯净背景带柔和光晕，精致 2.5D 手绘游戏 UI 图标风格，高细节，不要文字，不要水印")
}

internal fun itemCard(
    item: ItemState,
    holder: ArchiveCharacter?,
    versions: List<ItemVersion> = emptyList(),
): GlassCard {
    val g = gradeStyleOf(item)
    val gained = item.act == "得" || item.act.isBlank()
    val footer = buildString {
        append("第${item.chapter}章 ").append(if (gained) "获得" else item.act)
        if (holder != null) append(" · 持有者 ${holder.name}")
    }
    val history = versions.sortedWith(
        compareBy<ItemVersion> { if (it.chapter <= 0) Int.MAX_VALUE else it.chapter }
            .thenBy { it.holder }
    ).map { v ->
        buildString {
            append(if (v.chapter > 0) "第${v.chapter}章" else "章节未记")
            append(" · ").append(v.holder.ifBlank { "未知" })
            append(" · ").append(v.act)
            if (v.grade.isNotBlank()) append(" · ").append(v.grade)
            if (v.detail.isNotBlank()) {
                append("「").append(v.detail.take(20)).append(if (v.detail.length > 20) "…" else "").append("」")
            }
        }
    }
    return GlassCard(
        kind = "item",
        title = item.name,
        subtitle = item.grade.ifBlank { g.name } + " · " + item.kind.ifBlank { "物品" },
        glyph = glyphOf(item),
        seal = item.name.take(1),
        grade = item.grade.ifBlank { g.name },
        lines = buildList {
            add("类型" to item.kind.ifBlank { "物品" })
            add("品阶" to item.grade.ifBlank { g.name })
            if (!gained) add("去向" to item.act)
        },
        body = item.detail.ifBlank {
            "暂无详细介绍——可能原文没细写，或是旧版档案。点右上角「补全到最新／重新生成」后，新整理的物品会带上介绍。"
        },
        quote = item.note,
        footer = footer,
        chapter = item.chapter,
        artKey = artKeyOf(item.name),
        artPrompt = itemArtPrompt(item),
        history = history,
    )
}

internal fun techCard(t: TechState, holder: ArchiveCharacter?, label: String): GlassCard = GlassCard(
    kind = "tech",
    title = t.name,
    subtitle = listOf(
        label.ifBlank { "功法" },
        t.level.takeIf { it.isNotBlank() }.orEmpty(),
        t.prevLevel.takeIf { it.isNotBlank() && it != t.level }?.let { "原 $it" }.orEmpty(),
    ).filter { it.isNotBlank() }.joinToString(" · "),
    glyph = GlyphKind.SCROLL,
    seal = t.name.take(1),
    grade = "",
    lines = buildList {
        if (t.level.isNotBlank()) add("当前" to t.level)
        if (t.prevLevel.isNotBlank() && t.prevLevel != t.level) add("之前" to t.prevLevel)
        add("入档" to "第${t.chapter}章")
    },
    body = t.detail.ifBlank { "还没有这门${label.ifBlank { "功法" }}的介绍——旧版档案或原文未细写。" },
    footer = buildString {
        append("第${t.chapter}章 ")
        append(if (t.prevLevel.isNotBlank() && t.prevLevel != t.level) "${t.prevLevel} → ${t.level}" else "习得")
        if (holder != null) append(" · ${holder.name}")
    },
    chapter = t.chapter,
)

internal fun realmCard(st: StageState, holder: ArchiveCharacter?, label: String): GlassCard = GlassCard(
    kind = "realm",
    title = st.realm.ifBlank { "尚未记录" },
    subtitle = label,
    glyph = null,
    seal = st.realm.take(1),
    lines = buildList {
        if (st.identity.isNotBlank()) add("身份" to st.identity)
        if (st.realmChapter > 0) add("变动于" to "第${st.realmChapter}章")
        if (st.techs.isNotEmpty()) add("功法本事" to "${st.techs.size} 门")
        if (st.bag.isNotEmpty()) add("随身物品" to "${st.bag.size} 件")
    },
    body = "「$label」由 AI 从正文里提取：达到新境界、升职或地位变化时更新。",
    footer = holder?.let { "${it.name} · 截至本阶段" }.orEmpty(),
    chapter = st.realmChapter,
)

internal fun eventCard(ev: ArchiveEvent): GlassCard = GlassCard(
    kind = "event",
    title = ev.text,
    subtitle = listOf(ev.type.ifBlank { "事件" }, "第${ev.chapter}章").joinToString(" · "),
    glyph = null,
    seal = ev.type.take(1),
    lines = buildList {
        if (ev.type.isNotBlank()) add("类型" to ev.type)
        if (ev.people.isNotEmpty()) add("人物" to ev.people.joinToString("、"))
        if (ev.backfill && ev.reveal > 0) add("揭示于" to "第${ev.reveal}章")
    },
    body = "",
    footer = "点右下角可跳到正文第${ev.chapter}章",
    chapter = ev.chapter,
)

internal fun relationCard(r: ArchiveRelation, stage: ArchiveStage?): GlassCard = GlassCard(
    kind = "relation",
    title = "${r.a} ⇄ ${r.b}",
    subtitle = r.kind.ifBlank { "关系" },
    glyph = null,
    seal = r.kind.take(1),
    lines = buildList {
        add("关系" to r.kind.ifBlank { "其他" })
        add("起始" to "第${r.since}章")
        if (!r.active && r.until > 0) add("终止" to "第${r.until}章")
        add("状态" to if (r.active) "当前仍成立" else "已断")
        if (stage != null) add("阶段" to "${stage.name} · 第${stage.from}–${stage.to}章")
    },
    body = r.note.ifBlank { "关系走向来自正文里两人的互动记录。" },
    footer = "点人物头像可打开对应的人物档案",
)

/** 阶段状态里的关系变化（某人 ↔ 另一人，无完整 ArchiveRelation 时用）。 */
internal fun relChangeCard(r: RelChange, holder: ArchiveCharacter?): GlassCard = GlassCard(
    kind = "relation",
    title = "${holder?.name ?: "主角"} ⇄ ${r.other}",
    subtitle = r.kind.ifBlank { "关系" },
    glyph = null,
    seal = r.kind.take(1),
    lines = buildList {
        add("关系" to r.kind.ifBlank { "其他" })
        add("变化" to when (r.change) {
            "新" -> "新结识"
            "变" -> "关系变化"
            "断" -> "已断"
            else -> r.change.ifBlank { "关系" }
        })
        add("章节" to "第${r.chapter}章")
    },
    body = "",
    footer = "点右下角跳到正文第${r.chapter}章",
    chapter = r.chapter,
)

// ---------------------------------------------------------------------------
// 图片状态（M4 第三层：重点物品 AI 专属图，本地缓存 filesDir/archive_item_art）
// ---------------------------------------------------------------------------

internal class ArchiveArtState(
    private val appContext: Context,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val profileGateway: AiProfileGateway,
    private val imageGateway: AiImageGateway,
) {
    val images: SnapshotStateMap<String, String> = mutableStateMapOf()
    val generating: SnapshotStateMap<String, Boolean> = mutableStateMapOf()
    val errors: SnapshotStateMap<String, String> = mutableStateMapOf()
    var imageModelReady by mutableStateOf<Boolean?>(null)

    init {
        runCatching {
            artDir().listFiles()?.forEach { f ->
                if (f.isFile && f.length() > 0) images[f.nameWithoutExtension] = f.toUri().toString()
            }
        }
    }

    private fun artDir(): File = File(appContext.filesDir, "archive_item_art").apply { mkdirs() }

    fun refreshModelReady() {
        scope.launch {
            imageModelReady = runCatching {
                profileGateway.observeModels().first().any { m ->
                    m.enabled && AiCapability.IMAGE_GENERATION in AiImageModels.capabilities(m.modelId, m.capabilities)
                }
            }.getOrDefault(false)
        }
    }

    fun generate(card: GlassCard) {
        val key = card.artKey
        if (key.isBlank() || generating[key] == true) return
        generating[key] = true
        errors.remove(key)
        scope.launch {
            val res = runCatching {
                val model = profileGateway.observeModels().first()
                    .filter { it.enabled }
                    .firstOrNull { m ->
                        AiCapability.IMAGE_GENERATION in AiImageModels.capabilities(m.modelId, m.capabilities)
                    } ?: error("请先在「AI 设置」里添加支持生图的模型")
                val config = profileGateway.getModelConfig(model.id) ?: error("生图模型配置不可用")
                // 免费生图模型偶发限流/超时：失败自动重试一次（等 800ms）再报错
                val out = runCatching {
                    imageGateway.generate(
                        AiImageRequest(model = config, prompt = card.artPrompt.ifBlank { card.title })
                    )
                }.getOrElse { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    delay(800)
                    imageGateway.generate(
                        AiImageRequest(model = config, prompt = card.artPrompt.ifBlank { card.title })
                    )
                }
                withContext(Dispatchers.IO) {
                    val bmp = BitmapFactory.decodeByteArray(out.bytes, 0, out.bytes.size)
                        ?: error("生图结果无法解码")
                    val file = File(artDir(), "$key.jpg")
                    file.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
                    bmp.recycle()
                    file.toUri().toString()
                }
            }
            generating[key] = false
            res.onSuccess { images[key] = it }
                .onFailure {
                    val msg = it.message?.takeIf { m -> m.isNotBlank() } ?: "生图失败"
                    errors[key] = msg
                    appContext.toastOnUi("专属图生成失败：$msg")
                }
        }
    }
}

@Composable
internal fun rememberArchiveArt(): ArchiveArtState {
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val profileGateway: AiProfileGateway = koinInject()
    val imageGateway: AiImageGateway = koinInject()
    val state = remember { ArchiveArtState(appContext, scope, profileGateway, imageGateway) }
    LaunchedEffect(state) { state.refreshModelReady() }
    return state
}

// ---------------------------------------------------------------------------
// 物品视觉（M4 混合：AI 图 → 生成中转圈 → M1 图标 → M2 首字印）
// ---------------------------------------------------------------------------

@Composable
internal fun ItemVisual(
    glyph: GlyphKind,
    seal: String,
    grade: GradeStyle,
    artUri: String?,
    generating: Boolean,
    modifier: Modifier = Modifier,
    radius: Dp = 9.dp,
    glyphSize: Dp = 26.dp,
    sealFont: TextUnit = 18.sp,
    showSealWhenGlyphUnknown: Boolean = true,
) {
    val shape = RoundedCornerShape(radius)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(grade.border.copy(alpha = 0.26f), Color(0xFF0C0A14).copy(alpha = 0.55f))
                )
            )
            .border(1.dp, grade.border.copy(alpha = 0.72f), shape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            artUri != null -> AsyncImage(
                model = artUri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            generating -> CircularProgressIndicator(
                modifier = Modifier.size(glyphSize * 0.66f),
                strokeWidth = 2.dp,
                color = grade.light,
            )
            glyph != GlyphKind.BAG || !showSealWhenGlyphUnknown -> GlyphIcon(glyph, grade.light, Modifier.size(glyphSize))
            else -> Text(
                text = seal.take(1),
                color = grade.light,
                fontSize = sealFont,
                fontWeight = FontWeight.Black,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// T2 角色色光晕玻璃弹窗
// ---------------------------------------------------------------------------

@Composable
internal fun GlassCardOverlay(
    card: GlassCard,
    accent: Color,
    art: ArchiveArtState,
    onClose: () -> Unit,
    onJump: (Int) -> Unit,
    onOpenItems: (() -> Unit)? = null,
) {
    val grade = gradeStyle(card.grade)
    val artUri = if (card.artKey.isNotBlank()) art.images[card.artKey] else null
    val generating = card.artKey.isNotBlank() && art.generating[card.artKey] == true
    val err = if (card.artKey.isNotBlank()) art.errors[card.artKey] else null
    val shape = RoundedCornerShape(22.dp)

    Box(Modifier.fillMaxSize()) {
        // 遮罩：点空白关闭
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0x6B0C0815))
                .pointerInput(Unit) { detectTapGestures { onClose() } }
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 26.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .border(1.dp, accent.copy(alpha = 0.42f), shape)
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                // T2：烟墨玻璃打底 + 角色色光斑（左上主光、右下弱光）
                Canvas(Modifier.matchParentSize()) {
                    drawRect(Brush.linearGradient(listOf(Color(0xF22A2438), Color(0xF2100E1A))))
                    drawRect(
                        Brush.radialGradient(
                            colors = listOf(accent.copy(alpha = 0.38f), Color.Transparent),
                            center = Offset(size.width * 0.10f, size.height * 0.02f),
                            radius = size.width * 0.85f,
                        )
                    )
                    drawRect(
                        Brush.radialGradient(
                            colors = listOf(accent.copy(alpha = 0.20f), Color.Transparent),
                            center = Offset(size.width * 0.98f, size.height * 1.0f),
                            radius = size.width * 0.62f,
                        )
                    )
                }
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ItemVisual(
                            glyph = card.glyph ?: GlyphKind.BAG,
                            seal = card.seal,
                            grade = grade,
                            artUri = artUri,
                            generating = generating,
                            modifier = Modifier.size(50.dp),
                            radius = 14.dp,
                            glyphSize = 28.dp,
                            sealFont = 24.sp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                card.title,
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Black,
                                lineHeight = 23.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (card.subtitle.isNotBlank()) {
                                Text(
                                    card.subtitle,
                                    color = if (card.grade.isNotBlank() && card.kind == "item") grade.light else accent.copy(alpha = 0.92f).compositeWhite(),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                        if (artUri != null) {
                            Text(
                                "AI 专属图",
                                color = accent.compositeWhite(),
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Black,
                                modifier = Modifier
                                    .padding(start = 6.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(accent.copy(alpha = 0.22f))
                                    .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(99.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.10f))
                                .clickable { onClose() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("✕", color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (generating) {
                        Text(
                            "配图生成中（约 5–10 秒），先看文字…",
                            color = Color(0xFFFFD477),
                            fontSize = 10.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    if (err != null) {
                        Text(
                            "生图失败：$err",
                            color = Color(0xFFFF9C9C),
                            fontSize = 10.sp,
                            lineHeight = 15.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    Hairline(accent)
                    if (card.lines.isNotEmpty()) {
                        card.lines.forEach { (k, v) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(k, color = Color(0xFFD8D0E6), fontSize = 11.5.sp)
                                Text(v, color = Color(0xFF8DF0A0), fontSize = 11.5.sp, fontWeight = FontWeight.Black)
                            }
                        }
                        Hairline(accent)
                    }
                    if (card.fx.isNotBlank()) {
                        Text(
                            card.fx,
                            color = Color(0xFFFFE2A8),
                            fontSize = 10.5.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(accent.copy(alpha = 0.12f))
                                .border(1.dp, accent.copy(alpha = 0.24f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    if (card.body.isNotBlank()) {
                        Text(
                            card.body,
                            color = Color(0xFFEDE6F5),
                            fontSize = 12.5.sp,
                            lineHeight = 19.sp,
                        )
                    }
                    if (card.quote.isNotBlank()) {
                        Text(
                            "「${card.quote}」",
                            color = Color(0xFFC9BFD9),
                            fontSize = 10.5.sp,
                            fontStyle = FontStyle.Italic,
                            lineHeight = 16.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, start = 4.dp, end = 4.dp),
                        )
                    }
                    if (card.history.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Hairline(accent)
                        Text(
                            "变动沿革 · ${card.history.size} 条",
                            color = Color(0xFFD8D0E6),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                        card.history.take(5).forEach { line ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 1.5.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Box(
                                    Modifier
                                        .padding(top = 5.dp)
                                        .size(4.dp)
                                        .clip(CircleShape)
                                        .background(accent.copy(alpha = 0.85f))
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    line,
                                    color = Color(0xFFCFC6DF),
                                    fontSize = 10.5.sp,
                                    lineHeight = 15.sp,
                                )
                            }
                        }
                        if (card.history.size > 5) {
                            Text(
                                "…还有 ${card.history.size - 5} 条，点此看「全书物品」完整沿革 ›",
                                color = if (onOpenItems != null) accent.compositeWhite() else Color(0xFFA99FBB),
                                fontSize = 9.5.sp,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .clickable(enabled = onOpenItems != null) {
                                        onOpenItems?.let {
                                            onClose()
                                            it()
                                        }
                                    },
                            )
                        }
                    }
                    if (card.footer.isNotBlank()) {
                        Text(
                            card.footer,
                            color = Color(0xFFA99FBB),
                            fontSize = 9.5.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                        )
                    }
                    if (card.artKey.isNotBlank() || card.chapter > 0) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (card.artKey.isNotBlank()) {
                                when {
                                    art.imageModelReady == true -> GlassChip(
                                        text = if (artUri == null) "✦ 生成专属图" else "✦ 重新生成专属图",
                                        accent = accent,
                                        enabled = !generating,
                                    ) { art.generate(card) }
                                    art.imageModelReady == false -> Text(
                                        "未配置生图模型",
                                        color = Color(0xFFA99FBB),
                                        fontSize = 9.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    else -> Unit
                                }
                            }
                            if (card.chapter > 0) {
                                GlassChip(
                                    text = "跳到第 ${card.chapter} 章 ›",
                                    accent = accent,
                                    filled = true,
                                ) { onJump(card.chapter) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hairline(accent: Color) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .height(1.dp)
            .background(
                Brush.horizontalGradient(listOf(Color.Transparent, accent.copy(alpha = 0.5f), Color.Transparent))
            )
    )
}

@Composable
private fun GlassChip(
    text: String,
    accent: Color,
    filled: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val bg = if (filled) accent.copy(alpha = 0.85f) else accent.copy(alpha = 0.16f)
    val border = if (filled) accent else accent.copy(alpha = 0.45f)
    Text(
        text,
        color = if (filled) Color.White else accent.compositeWhite().copy(alpha = if (enabled) 0.95f else 0.45f),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(99.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** 角色色在深底上提亮，保证文字可读（避免暗色角色字发灰）。 */
private fun Color.compositeWhite(): Color = Color(
    red = (red * 0.72f + 1f * 0.28f),
    green = (green * 0.72f + 1f * 0.28f),
    blue = (blue * 0.72f + 1f * 0.28f),
    alpha = alpha,
)
