package io.legado.app.ui.book.archive

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.domain.model.ArchiveCharacter
import io.legado.app.domain.model.ArchivePalette
import io.legado.app.domain.model.BookArchive
import io.legado.app.ui.book.archive.BookArchiveUiState
import kotlin.math.cos
import kotlin.math.sin

/** 主角头像框：内置 6 款，按书的主题语义自动选一款，点主角头像循环切换。 */
internal val FRAME_NAMES = listOf("鎏金", "烈焰", "青竹", "星河", "雷纹", "墨印")
internal const val FRAME_COUNT = 6

internal fun hueColor(hue: Int, sat: Float, light: Float): Color {
    val h = ((hue % 360) + 360) % 360
    return Color.hsl(h.toFloat(), sat.coerceIn(0f, 1f), light.coerceIn(0f, 1f))
}

internal fun charColor(c: ArchiveCharacter): Color = hueColor(c.hue, c.sat / 100f, c.light / 100f)

internal fun relColor(kind: String): Color = Color(ArchivePalette.relColorArgb(kind))

internal data class ArchiveTone(
    val strong: Color,
    val deep: Color,
    val soft: Color,
    val accent: Color,
) {
    companion object {
        fun of(hue: Int): ArchiveTone = ArchiveTone(
            strong = hueColor(hue, 0.52f, 0.33f),
            deep = hueColor(hue + 18, 0.55f, 0.17f),
            soft = hueColor(hue, 0.45f, 0.92f),
            accent = hueColor(hue + 24, 0.72f, 0.50f),
        )
    }
}

internal fun effectiveFrame(state: BookArchiveUiState, archive: BookArchive): Int {
    if (state.frameStyle >= 0) return state.frameStyle % FRAME_COUNT
    return ArchivePalette.autoFrame(archive.theme.semantic) % FRAME_COUNT
}

/** 面板皮肤：combat = 装备栏（境界/功法/装备格）；daily = 随身面板（身份/本事/随身格）；mystery = 线索面板（身份/技能/线索格）。 */
internal fun effectiveMode(state: BookArchiveUiState, archive: BookArchive): String = when (state.modeStyle) {
    0 -> "combat"
    1 -> "daily"
    2 -> "mystery"
    else -> when (archive.theme.mode) {
        "combat" -> "combat"
        "mystery" -> "mystery"
        else -> "daily"
    }
}

/** 面板文案（按皮肤切换叫法，避免都市文里出现「境界/功法/装备」）。 */
internal data class ModeLabels(
    val realm: String,
    val tech: String,
    val item: String,
    val panel: String,
    val panelHint: String,
    val slotsTitle: String,
) {
    companion object {
        fun of(mode: String): ModeLabels = when (mode) {
            "mystery" -> ModeLabels(
                realm = "身份",
                tech = "技能",
                item = "物品",
                panel = "线索面板",
                panelHint = "点格子看详情 · 线索/道具/随身/身份/信物",
                slotsTitle = "线索格",
            )
            "daily" -> ModeLabels(
                realm = "身份地位",
                tech = "本事",
                item = "物件",
                panel = "随身面板",
                panelHint = "点格子看详情 · 手机/车/资产/证件/信物",
                slotsTitle = "随身格",
            )
            else -> ModeLabels(
                realm = "境界",
                tech = "功法",
                item = "装备",
                panel = "装备栏",
                panelHint = "点格子看详情 · 点主角头像换金框",
                slotsTitle = "装备格",
            )
        }
    }
}

/** 普通人物头像：语义色圆底 + 与主角的关系色外环。 */
@Composable
internal fun CharAvatar(
    c: ArchiveCharacter,
    size: Dp,
    modifier: Modifier = Modifier,
    ring: Boolean = true,
) {
    val base = charColor(c)
    val ringColor = when {
        c.relKind.isBlank() -> Color(0x1F000000)
        else -> relColor(c.relKind)
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        if (ring) {
            Box(
                Modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(ringColor)
            )
        }
        Box(
            modifier = Modifier
                .size(if (ring) size - 5.dp else size)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            hueColor(c.hue, (c.sat + 10) / 100f, (c.light + 12) / 100f),
                            base,
                        )
                    )
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = c.name.take(1),
                color = Color.White,
                fontSize = (size.value * 0.36f).sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** 主角头像：带炫酷动态框（6 款）。 */
@Composable
internal fun HeroAvatar(
    name: String,
    hue: Int,
    sat: Float,
    light: Float,
    frame: Int,
    size: Dp,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val transition = rememberInfiniteTransition(label = "heroFrame")
    val rot by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "rot",
    )
    Box(
        modifier = modifier
            .size(size)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawHeroFrame(frame, rot, hue)
        }
        Box(
            modifier = Modifier
                .size(size * 0.60f)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            hueColor(hue, sat.coerceAtLeast(0.52f), (light + 0.12f).coerceAtMost(0.62f)),
                            hueColor(hue, sat.coerceAtLeast(0.52f), light.coerceAtLeast(0.24f)),
                        )
                    )
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name.take(1),
                color = Color.White,
                fontSize = (size.value * 0.26f).sp,
                fontWeight = FontWeight.Black,
            )
        }
    }
}

private fun DrawScope.diamond(p: Offset, r: Float, color: Color) {
    val path = Path().apply {
        moveTo(p.x, p.y - r)
        lineTo(p.x + r, p.y)
        lineTo(p.x, p.y + r)
        lineTo(p.x - r, p.y)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawHeroFrame(style: Int, rot: Float, hue: Int) {
    val c = center
    val ar = size.minDimension * 0.30f // 头像圆半径
    when (style) {
        1 -> { // 烈焰
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x88FF7A2E), Color(0x33FF5A1C), Color(0x00FF7A2E)),
                    center = c,
                    radius = ar + 26.dp.toPx(),
                ),
                radius = ar + 26.dp.toPx(),
                center = c,
            )
            val flame = listOf(
                Color(0xFFFFE08A), Color(0xFFFF9A3D), Color(0xFFE8401C),
                Color(0xFFFFB03A), Color(0xFFFFE08A),
            )
            rotate(rot, c) {
                drawCircle(
                    brush = Brush.sweepGradient(flame, c),
                    radius = ar + 8.dp.toPx(),
                    center = c,
                    style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            drawCircle(
                color = Color(0xCCFFD27A),
                radius = ar + 4.dp.toPx(),
                center = c,
                style = Stroke(width = 1.3.dp.toPx()),
            )
            rotate(rot * 1.7f, c) {
                for (i in 0 until 18) {
                    val rad = Math.toRadians((i * 20.0))
                    val base = ar + 9.dp.toPx()
                    val tip = ar + (if (i % 2 == 0) 18.dp else 13.dp).toPx()
                    val p1 = Offset(c.x + cos(rad - 0.055).toFloat() * base, c.y + sin(rad - 0.055).toFloat() * base)
                    val p2 = Offset(c.x + cos(rad + 0.055).toFloat() * base, c.y + sin(rad + 0.055).toFloat() * base)
                    val p3 = Offset(c.x + cos(rad).toFloat() * tip, c.y + sin(rad).toFloat() * tip)
                    val path = Path().apply {
                        moveTo(p1.x, p1.y)
                        lineTo(p3.x, p3.y)
                        lineTo(p2.x, p2.y)
                        close()
                    }
                    drawPath(path, color = if (i % 3 == 0) Color(0xFFFFD166) else Color(0xFFFF7A2E), alpha = 0.92f)
                }
            }
        }

        2 -> { // 青竹
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x776FE08A), Color(0x00A8E6A0)),
                    center = c,
                    radius = ar + 26.dp.toPx(),
                ),
                radius = ar + 26.dp.toPx(),
                center = c,
            )
            val greens = listOf(
                Color(0xFFDDF3BC), Color(0xFF7CC576), Color(0xFF2E8B57),
                Color(0xFFB8E6A0), Color(0xFFDDF3BC),
            )
            rotate(rot, c) {
                drawCircle(
                    brush = Brush.sweepGradient(greens, c),
                    radius = ar + 8.dp.toPx(),
                    center = c,
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            rotate(-rot * 0.6f, c) {
                for (i in 0 until 4) {
                    val rad = Math.toRadians((i * 90.0))
                    val p = Offset(
                        c.x + cos(rad).toFloat() * (ar + 15.dp.toPx()),
                        c.y + sin(rad).toFloat() * (ar + 15.dp.toPx()),
                    )
                    diamond(p, 4.6.dp.toPx(), Color(0xFFE6F7C8))
                    diamond(p, 2.2.dp.toPx(), Color(0xFF3E8B4E))
                }
            }
            drawCircle(
                color = Color(0xCCCDEFC0),
                radius = ar + 4.dp.toPx(),
                center = c,
                style = Stroke(width = 1.2.dp.toPx()),
            )
        }

        3 -> { // 星河
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x776C63FF), Color(0x3335C8F5), Color(0x008B7CFF)),
                    center = c,
                    radius = ar + 26.dp.toPx(),
                ),
                radius = ar + 26.dp.toPx(),
                center = c,
            )
            val holo = listOf(
                Color(0xFF9C8CFF), Color(0xFF35C8F5), Color(0xFFF27AB5),
                Color(0xFFFFE07A), Color(0xFF8B7CFF),
            )
            rotate(rot, c) {
                drawCircle(
                    brush = Brush.sweepGradient(holo, c),
                    radius = ar + 8.5.dp.toPx(),
                    center = c,
                    style = Stroke(width = 5.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            drawCircle(
                color = Color(0x66FFFFFF),
                radius = ar + 4.5.dp.toPx(),
                center = c,
                style = Stroke(width = 1.dp.toPx()),
            )
            rotate(-rot, c) {
                for (i in 0 until 12) {
                    val rad = Math.toRadians((i * 30.0))
                    val rr = ar + (if (i % 2 == 0) 15.dp else 13.dp).toPx()
                    val p = Offset(c.x + cos(rad).toFloat() * rr, c.y + sin(rad).toFloat() * rr)
                    val tw = 0.35f + 0.5f * (0.5f + 0.5f * sin(i * 1.7f + rot / 26f))
                    drawCircle(
                        color = if (i % 3 == 0) Color(0xFFFFF2B0) else Color(0xFFFFFFFF),
                        radius = (if (i % 4 == 0) 2.2f else 1.4f).dp.toPx(),
                        center = p,
                        alpha = tw,
                    )
                }
            }
        }

        4 -> { // 雷纹
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x778B5CF6), Color(0x00B79CFF)),
                    center = c,
                    radius = ar + 26.dp.toPx(),
                ),
                radius = ar + 26.dp.toPx(),
                center = c,
            )
            val purple = listOf(
                Color(0xFFEDE3FF), Color(0xFF9B6DFF), Color(0xFF4C1D95),
                Color(0xFFB79CFF), Color(0xFFEDE3FF),
            )
            rotate(rot, c) {
                drawCircle(
                    brush = Brush.sweepGradient(purple, c),
                    radius = ar + 8.dp.toPx(),
                    center = c,
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            for (k in 0 until 3) {
                val startDeg = rot + k * 120f
                val path = Path()
                for (j in 0..7) {
                    val deg = startDeg + j * 4.2f
                    val rad = Math.toRadians(deg.toDouble())
                    val rr = ar + (if (j % 2 == 0) 9.dp else 20.dp).toPx()
                    val px = c.x + cos(rad).toFloat() * rr
                    val py = c.y + sin(rad).toFloat() * rr
                    if (j == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                drawPath(
                    path = path,
                    color = Color(0xFFF1E8FF),
                    alpha = 0.95f,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            drawCircle(
                color = Color(0x88E6DBFF),
                radius = ar + 4.dp.toPx(),
                center = c,
                style = Stroke(width = 1.1.dp.toPx()),
            )
        }

        5 -> { // 墨印
            drawCircle(
                color = Color(0xFFFFF6DD),
                radius = ar + 13.dp.toPx(),
                center = c,
                style = Stroke(width = 1.dp.toPx()),
            )
            drawCircle(
                color = Color(0xFF2B2622),
                radius = ar + 8.dp.toPx(),
                center = c,
                style = Stroke(width = 4.5.dp.toPx()),
            )
            drawCircle(
                color = Color(0xFFC9A227),
                radius = ar + 4.6.dp.toPx(),
                center = c,
                style = Stroke(width = 1.3.dp.toPx()),
            )
            val seal = 15.dp.toPx()
            val left = c.x + (ar + 2.dp.toPx()) * 0.66f
            val top = c.y + (ar + 2.dp.toPx()) * 0.66f
            drawRoundRect(
                color = Color(0xFFB3261E),
                topLeft = Offset(left, top),
                size = Size(seal, seal),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
            )
            drawRect(
                color = Color(0xE6FFFFFF),
                topLeft = Offset(left + seal * 0.24f, top + seal * 0.28f),
                size = Size(seal * 0.52f, seal * 0.11f),
            )
            drawRect(
                color = Color(0xE6FFFFFF),
                topLeft = Offset(left + seal * 0.24f, top + seal * 0.50f),
                size = Size(seal * 0.34f, seal * 0.11f),
            )
            drawRect(
                color = Color(0xE6FFFFFF),
                topLeft = Offset(left + seal * 0.24f, top + seal * 0.70f),
                size = Size(seal * 0.46f, seal * 0.11f),
            )
        }

        else -> { // 0 鎏金
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x99FFD978), Color(0x33FFC94A), Color(0x00FFD978)),
                    center = c,
                    radius = ar + 26.dp.toPx(),
                ),
                radius = ar + 26.dp.toPx(),
                center = c,
            )
            val gold = listOf(
                Color(0xFFFCEBB0), Color(0xFFD4A13C), Color(0xFFFFF6CE),
                Color(0xFFA97A1F), Color(0xFFFCEBB0),
            )
            rotate(rot, c) {
                drawCircle(
                    brush = Brush.sweepGradient(gold, c),
                    radius = ar + 8.dp.toPx(),
                    center = c,
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
                )
                drawCircle(
                    color = Color(0x55FFFFFF),
                    radius = ar + 8.dp.toPx(),
                    center = c,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
            drawCircle(
                color = Color(0xCCFFE9A8),
                radius = ar + 4.dp.toPx(),
                center = c,
                style = Stroke(width = 1.4.dp.toPx()),
            )
            rotate(-rot * 0.8f, c) {
                for (i in 0 until 12) {
                    val rad = Math.toRadians((i * 30.0))
                    val rr = ar + 15.dp.toPx()
                    val p = Offset(c.x + cos(rad).toFloat() * rr, c.y + sin(rad).toFloat() * rr)
                    drawCircle(
                        color = if (i % 3 == 0) Color(0xFFFFF0B8) else Color(0x99FFE08A),
                        radius = (if (i % 3 == 0) 2.4f else 1.3f).dp.toPx(),
                        center = p,
                    )
                }
            }
        }
    }
}
