package io.legado.app.ui.book.read.sheet

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.feature.reader.theme.ReaderChapterTheme
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.ReadBookIntent
import io.legado.app.ui.theme.LegadoTheme
import kotlinx.coroutines.delay

/**
 * 阅读主题选择面板（章首封面 / 章节页眉样式）：
 * 掌阅封面（原默认）、卷首画报、书脊页眉、封面暗纹、卷首分隔页 + 自定义面板。
 * 可「仅这本书」或「设为全局默认」，改动即时应用到当前书并重新排版。
 */
@Composable
fun ChapterThemeContent(
    onIntent: (ReadBookIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bookUrl = ReadBook.book?.bookUrl
    var config by remember(bookUrl) { mutableStateOf(ReaderChapterTheme.current(bookUrl)) }
    var perBook by remember(bookUrl) { mutableStateOf(ReaderChapterTheme.hasBookOverride(bookUrl)) }
    var dirty by remember(bookUrl) { mutableStateOf(false) }

    // 去抖：样式点击即时生效，滑杆拖动时合并连续改动
    LaunchedEffect(config, perBook, dirty) {
        if (!dirty) return@LaunchedEffect
        delay(if (config.style == ReaderChapterTheme.STYLE_CUSTOM) 40 else 0)
        ReaderChapterTheme.apply(bookUrl, config, perBook)
        onIntent(ReadBookIntent.RefreshChapterTheme)
        dirty = false
    }

    fun update(next: ReaderChapterTheme.Config) {
        config = next
        dirty = true
    }

    val accent = Color(config.accentArgb)

    Column(modifier = modifier.fillMaxWidth()) {
        // ── 作用范围 ──
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "阅读主题",
                color = LegadoTheme.colorScheme.onSurface,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            ScopePill("仅这本书", selected = perBook) {
                if (!perBook) {
                    ReaderChapterTheme.clearBookOverride(bookUrl)
                    perBook = true
                    dirty = true
                }
            }
            Spacer(Modifier.width(8.dp))
            ScopePill("全局默认", selected = !perBook) {
                if (perBook) {
                    ReaderChapterTheme.clearBookOverride(bookUrl)
                    perBook = false
                    dirty = true
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "首页整屏封面保持不变；其余章节首页按所选主题绘制，阅读菜单与「阅读设置 → 外观」均可切换。",
            color = LegadoTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
            lineHeight = 15.sp,
        )
        Spacer(Modifier.height(12.dp))

        // ── 预设样式横向卡片 ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ReaderChapterTheme.styles.forEach { info ->
                val selected = config.renderStyle == info.style || (info.style == ReaderChapterTheme.STYLE_DEFAULT && config.style == ReaderChapterTheme.STYLE_DEFAULT)
                StylePreviewCard(
                    style = info.style,
                    title = info.title,
                    desc = info.desc,
                    accent = accent,
                    titleColor = LegadoTheme.colorScheme.onSurface,
                    pageColor = LegadoTheme.colorScheme.surfaceContainerLow,
                    selected = selected && config.style != ReaderChapterTheme.STYLE_CUSTOM,
                    onClick = {
                        update(config.copy(style = info.style))
                        dirty = true
                    },
                )
            }
        }
        Spacer(Modifier.height(14.dp))

        // ── 自定义面板 ──
        val customActive = config.style == ReaderChapterTheme.STYLE_CUSTOM
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(LegadoTheme.colorScheme.surfaceContainerLow)
                .border(
                    width = if (customActive) 1.5.dp else 1.dp,
                    color = if (customActive) accent else LegadoTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(16.dp),
                )
                .padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "自定义",
                        color = LegadoTheme.colorScheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = if (customActive) "正在使用自定义主题（基于「${baseTitle(config.customBase)}」）" else "点选任意一项即启用自定义主题",
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                }
                if (customActive) {
                    Text(
                        text = "恢复掌阅封面",
                        color = accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                update(ReaderChapterTheme.Config(style = ReaderChapterTheme.STYLE_DEFAULT))
                                dirty = true
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "基底样式",
                color = LegadoTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(1, 2, 3, 4).forEach { base ->
                    val selected = config.renderStyle == base
                    ScopePill(
                        text = baseTitle(base),
                        selected = selected,
                        accent = accent,
                    ) {
                        update(
                            config.copy(
                                style = ReaderChapterTheme.STYLE_CUSTOM,
                                customBase = base,
                            )
                        )
                        dirty = true
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "主题主色",
                color = LegadoTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ReaderChapterTheme.accentChoices.forEach { (name, argb) ->
                    val selected = config.accentArgb == argb
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(
                                width = if (selected) 2.5.dp else 1.dp,
                                color = if (selected) LegadoTheme.colorScheme.onSurface else Color.White.copy(alpha = 0.35f),
                                shape = CircleShape,
                            )
                            .clickable {
                                update(
                                    config.copy(
                                        style = ReaderChapterTheme.STYLE_CUSTOM,
                                        accentArgb = argb,
                                    )
                                )
                                dirty = true
                            },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "显示章节标题",
                        color = LegadoTheme.colorScheme.onSurface,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "在章首页眉中显示「第 N 章 · 章节名」",
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                    )
                }
                Switch(
                    checked = config.showTitle,
                    onCheckedChange = {
                        update(
                            config.copy(
                                style = ReaderChapterTheme.STYLE_CUSTOM,
                                showTitle = it,
                            )
                        )
                        dirty = true
                    },
                )
            }
            Spacer(Modifier.height(4.dp))
            SliderRow(
                label = "标题字号",
                valueText = "${(config.titleScale * 100).toInt()}%",
                value = config.titleScale,
                range = 0.75f..1.4f,
                accent = accent,
                onChange = {
                    update(
                        config.copy(
                            style = ReaderChapterTheme.STYLE_CUSTOM,
                            titleScale = it,
                        )
                    )
                    dirty = true
                },
            )
            SliderRow(
                label = "暗纹浓度",
                valueText = "${(config.coverAlpha * 100).toInt()}%",
                value = config.coverAlpha,
                range = 0.04f..0.4f,
                accent = accent,
                onChange = {
                    update(
                        config.copy(
                            style = ReaderChapterTheme.STYLE_CUSTOM,
                            coverAlpha = it,
                        )
                    )
                    dirty = true
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "提示：滚动阅读模式下章节页眉的留白会随排版自然生效；封面主题只影响章首页，不改变正文内容。",
            color = LegadoTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
}

private fun baseTitle(base: Int): String = when (base) {
    1 -> "卷首画报"
    2 -> "书脊页眉"
    3 -> "封面暗纹"
    4 -> "卷首分隔页"
    else -> "卷首画报"
}

@Composable
private fun ScopePill(
    text: String,
    selected: Boolean,
    accent: Color = LegadoTheme.colorScheme.primary,
    onClick: () -> Unit,
) {
    val bg = if (selected) accent.copy(alpha = 0.16f) else Color.Transparent
    val fg = if (selected) accent else LegadoTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(
                width = 1.dp,
                color = if (selected) accent.copy(alpha = 0.6f) else LegadoTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                shape = RoundedCornerShape(50),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(text = text, color = fg, fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun StylePreviewCard(
    style: Int,
    title: String,
    desc: String,
    accent: Color,
    titleColor: Color,
    pageColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val borderColor = if (selected) accent else LegadoTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    Column(
        modifier = Modifier
            .width(128.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) accent.copy(alpha = 0.08f) else Color.Transparent)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(pageColor),
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                val pad = w * 0.08f
                val bandTop = h * 0.12f
                val bandH = h * 0.5f
                val bandW = w - pad * 2
                val textCol = titleColor
                when (style) {
                    1 -> {
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                listOf(Color(0xFF3A3A3A), accent.copy(alpha = 0.85f)),
                            ),
                            topLeft = Offset(pad, bandTop),
                            size = Size(bandW, bandH),
                            cornerRadius = CornerRadius(5f, 5f),
                        )
                        drawRect(accent, topLeft = Offset(pad + 5f, bandTop + bandH * 0.45f), size = Size(2.5f, bandH * 0.4f))
                        drawRect(Color.White.copy(alpha = 0.9f), topLeft = Offset(pad + 11f, bandTop + bandH * 0.62f), size = Size(bandW * 0.45f, 4f))
                        drawRect(Color.White.copy(alpha = 0.55f), topLeft = Offset(pad + 11f, bandTop + bandH * 0.48f), size = Size(bandW * 0.2f, 2.5f))
                    }
                    2 -> {
                        drawRoundRect(
                            color = textCol.copy(alpha = 0.06f),
                            topLeft = Offset(pad, bandTop),
                            size = Size(bandW, bandH),
                            cornerRadius = CornerRadius(5f, 5f),
                        )
                        drawRoundRect(
                            color = accent.copy(alpha = 0.35f),
                            topLeft = Offset(pad, bandTop),
                            size = Size(bandH * 0.62f, bandH),
                            cornerRadius = CornerRadius(4f, 4f),
                        )
                        drawRect(accent, topLeft = Offset(pad + bandH * 0.72f, bandTop + bandH * 0.22f), size = Size(2.5f, bandH * 0.56f))
                        drawRect(textCol.copy(alpha = 0.8f), topLeft = Offset(pad + bandH * 0.85f, bandTop + bandH * 0.52f), size = Size(bandW * 0.4f, 4f))
                        drawRect(accent.copy(alpha = 0.7f), topLeft = Offset(pad + bandH * 0.85f, bandTop + bandH * 0.3f), size = Size(bandW * 0.16f, 2.5f))
                    }
                    3 -> {
                        drawRoundRect(
                            color = accent.copy(alpha = 0.10f),
                            topLeft = Offset(pad, bandTop),
                            size = Size(bandW, bandH),
                            cornerRadius = CornerRadius(5f, 5f),
                        )
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                listOf(accent.copy(alpha = 0.22f), Color.Transparent),
                            ),
                            topLeft = Offset(pad, bandTop),
                            size = Size(bandW, bandH),
                            cornerRadius = CornerRadius(5f, 5f),
                        )
                        drawRect(accent, topLeft = Offset(pad + 5f, bandTop + bandH * 0.42f), size = Size(2.5f, bandH * 0.42f))
                        drawRect(textCol.copy(alpha = 0.85f), topLeft = Offset(pad + 11f, bandTop + bandH * 0.6f), size = Size(bandW * 0.42f, 4f))
                        drawRect(accent, topLeft = Offset(pad + 11f, bandTop + bandH * 0.42f), size = Size(bandW * 0.18f, 2.5f))
                    }
                    4 -> {
                        val sq = bandH * 0.72f
                        drawRoundRect(
                            color = accent.copy(alpha = 0.25f),
                            topLeft = Offset(pad, bandTop + (bandH - sq) / 2f),
                            size = Size(sq, sq),
                            cornerRadius = CornerRadius(4f, 4f),
                        )
                        drawRect(accent, topLeft = Offset(pad + sq + 7f, bandTop + bandH * 0.36f), size = Size(bandW * 0.16f, 2.5f))
                        drawRect(textCol.copy(alpha = 0.85f), topLeft = Offset(pad + sq + 7f, bandTop + bandH * 0.56f), size = Size(bandW * 0.4f, 4f))
                        drawRect(
                            brush = Brush.horizontalGradient(
                                listOf(accent, Color.Transparent),
                            ),
                            topLeft = Offset(pad + sq + 7f, bandTop + bandH * 0.78f),
                            size = Size(bandW - sq - 7f, 1.5f),
                        )
                    }
                    else -> {
                        val cardW = bandW * 0.44f
                        val cardH = bandH
                        drawRoundRect(
                            color = accent.copy(alpha = 0.25f),
                            topLeft = Offset(pad + bandW - cardW, bandTop),
                            size = Size(cardW, cardH),
                            cornerRadius = CornerRadius(4f, 4f),
                        )
                    }
                }
                // 正文示意行
                if (style != 1) {
                    drawRect(textCol.copy(alpha = 0.20f), topLeft = Offset(pad, h * 0.74f), size = Size(bandW, 2.5f))
                    drawRect(textCol.copy(alpha = 0.20f), topLeft = Offset(pad, h * 0.84f), size = Size(bandW * 0.86f, 2.5f))
                    drawRect(textCol.copy(alpha = 0.20f), topLeft = Offset(pad, h * 0.94f), size = Size(bandW * 0.62f, 2.5f))
                } else {
                    drawRect(textCol.copy(alpha = 0.20f), topLeft = Offset(pad, h * 0.72f), size = Size(bandW * 0.9f, 2.5f))
                }
            }
            if (selected) {
                Text(
                    text = "已选",
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(50))
                        .background(accent)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = title,
            color = LegadoTheme.colorScheme.onSurface,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = desc,
            color = LegadoTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
            lineHeight = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                color = LegadoTheme.colorScheme.onSurface,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                color = accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.fillMaxWidth().height(28.dp),
        )
    }
}
