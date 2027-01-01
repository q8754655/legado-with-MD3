package io.legado.app.ui.book.archive

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import io.legado.app.domain.model.ArchivePalette
import io.legado.app.domain.model.ItemState

/**
 * 物品/装备图片方案 M4（混合）的离线两层：
 *  - M1：内置矢量图标库（按名称关键词 → 大类图标，品阶色染线）；
 *  - M2：首字印（名字首字 + 玻璃篆印，兜底）。
 * 第三层 M3（重点物品 AI 专属图）在 ArchiveGlass.kt。
 */
internal data class GradeStyle(
    val tier: Int,
    val name: String,
    val border: Color,
    val light: Color,
) {
    val stars: String get() = "★".repeat(tier + 1)
}

internal fun gradeStyle(grade: String): GradeStyle = when (ArchivePalette.gradeTier(grade)) {
    4 -> GradeStyle(4, "传说", Color(0xFFE0862A), Color(0xFFFFB86E))
    3 -> GradeStyle(3, "史诗", Color(0xFF8A4FD8), Color(0xFFC9A4FF))
    2 -> GradeStyle(2, "精良", Color(0xFF3B7DDD), Color(0xFF8CC4FF))
    1 -> GradeStyle(1, "良品", Color(0xFF2E9E6B), Color(0xFF8FE3B8))
    else -> GradeStyle(0, "凡品", Color(0xFF6C7280), Color(0xFFC8CDD8))
}

internal fun gradeStyleOf(item: ItemState): GradeStyle = gradeStyle(item.grade)

internal enum class GlyphKind {
    SWORD, BLADE, ARMOR, BOOTS, RING, PENDANT, PILL, SCROLL, TOKEN, FANG, GEM, PHONE, CAR, HOUSE, DOC, KEY, GIFT, BAG
}

/** M1：物品 → 矢量图标大类（先看名字关键词，再看 kind 大类）。 */
internal fun glyphOf(item: ItemState): GlyphKind {
    val n = item.name
    val k = item.kind
    fun has(vararg cs: String) = cs.any { n.contains(it) }
    return when {
        has("手机", "电话", "电脑", "相机", "平板", "耳机", "手表", "芯片") || k == "电子" -> GlyphKind.PHONE
        has("车", "摩托", "飞机", "游艇", "单车", "座驾") || k == "交通" -> GlyphKind.CAR
        has("房", "别墅", "楼", "宅", "庄园", "店铺", "公司", "集团", "大厦") || k == "资产" -> GlyphKind.HOUSE
        has("证", "照", "合同", "协议", "文凭", "档案", "契约") || k == "证件" -> GlyphKind.DOC
        has("钥匙", "钥") -> GlyphKind.KEY
        has("礼", "花", "照片", "情书", "蛋糕", "信物") || k == "信物" -> GlyphKind.GIFT
        has("戒", "环", "镯") -> GlyphKind.RING
        has("链", "坠", "佩", "项链", "手链") -> GlyphKind.PENDANT
        has("靴", "履", "鞋") -> GlyphKind.BOOTS
        has("盔", "冠", "帽") -> GlyphKind.ARMOR
        has("甲", "铠", "袍", "盾", "衣") || k == "防具" -> GlyphKind.ARMOR
        has("剑") -> GlyphKind.SWORD
        has("刀") -> GlyphKind.BLADE
        has("枪", "矛", "箭", "弓", "弩", "戟", "棒", "棍", "锤", "鞭", "斧") -> GlyphKind.SWORD
        k == "兵器" -> GlyphKind.SWORD
        has("丹", "丸", "药", "散", "膏", "液") || k == "丹药" -> GlyphKind.PILL
        has("符", "卷", "册", "书", "经", "诀", "典", "图") || k == "符箓" || k == "秘籍" -> GlyphKind.SCROLL
        has("令", "牌", "徽", "章", "印") -> GlyphKind.TOKEN
        has("牙", "爪", "骨", "角", "鳞", "羽", "翼") -> GlyphKind.FANG
        has("晶", "石", "玉", "珠", "宝石", "钻", "矿") -> GlyphKind.GEM
        else -> GlyphKind.BAG
    }
}

// ---------------------------------------------------------------------------
// 槽位（战斗文装备栏 / 都市文随身面板）
// ---------------------------------------------------------------------------

internal val COMBAT_SLOTS = listOf("武器", "护甲", "靴子", "戒指", "饰品", "徽章")
internal val DAILY_SLOTS = listOf("随身", "代步", "资产", "证件", "信物", "收藏")
/** 悬疑 / 无限流 / 规则怪谈：线索面板 */
internal val MYSTERY_SLOTS = listOf("线索", "道具", "随身", "身份", "信物", "收藏")

internal fun isDailyMode(mode: String): Boolean = mode == "daily"
internal fun isMysteryMode(mode: String): Boolean = mode == "mystery"

/** 物品该放进哪个槽；null = 进下方「物品」条，不占格子。 */
internal fun slotOf(item: ItemState, mode: String): String? {
    val n = item.name
    val k = item.kind
    return when (mode) {
        "mystery" -> when {
            k == "电子" || n.contains("手机") || n.contains("钥匙") || n.contains("手表") ||
                n.contains("相机") || n.contains("电脑") || n.contains("手电") || n.contains("耳机") -> "随身"
            k == "证件" || n.contains("证") || n.contains("工牌") || n.contains("门禁") ||
                n.contains("通行") || n.contains("令牌") -> "身份"
            k == "信物" || k == "饰物" || n.contains("信物") || n.contains("礼") || n.contains("戒") ||
                n.contains("项链") || n.contains("花") || n.contains("照片") || n.contains("吊坠") || n.contains("镯") -> "信物"
            k == "丹药" || k == "符箓" || k == "秘籍" || n.contains("玉") || n.contains("珠") || n.contains("古董") ||
                n.contains("宝石") || n.contains("晶") || n.contains("丹") -> "收藏"
            k == "杂物" || n.contains("线索") || n.contains("纸条") || n.contains("日记") || n.contains("笔记") ||
                n.contains("规则") || n.contains("守则") || n.contains("信件") || n.contains("书信") ||
                n.contains("信封") || n.contains("档案") || n.contains("卷宗") || n.contains("地图") ||
                n.contains("录音") || n.contains("录像") || n.contains("报告") || n.contains("新闻") ||
                n.contains("报纸") || n.contains("便签") -> "线索"
            else -> "道具"
        }
        "daily" -> when {
            k == "电子" || n.contains("手机") || n.contains("钥匙") || n.contains("电脑") ||
                n.contains("相机") || n.contains("手表") || n.contains("耳机") || n.contains("平板") -> "随身"
            k == "交通" || n.contains("车") || n.contains("摩托") || n.contains("飞机") || n.contains("游艇") -> "代步"
            k == "资产" || n.contains("房") || n.contains("别墅") || n.contains("楼") || n.contains("公司") ||
                n.contains("股权") || n.contains("股份") || n.contains("股票") || n.contains("基金") ||
                n.contains("店铺") || n.contains("地产") || n.contains("大厦") -> "资产"
            k == "证件" || n.contains("证") || n.contains("执照") || n.contains("成绩单") || n.contains("奖状") ||
                n.contains("合同") || n.contains("协议") || n.contains("文凭") || n.contains("档案") -> "证件"
            k == "信物" || k == "饰物" || n.contains("信物") || n.contains("礼") || n.contains("戒") ||
                n.contains("项链") || n.contains("花") || n.contains("照片") || n.contains("情书") ||
                n.contains("日记") || n.contains("吊坠") || n.contains("镯") -> "信物"
            k == "丹药" || k == "符箓" || k == "秘籍" || n.contains("玉") || n.contains("珠") ||
                n.contains("古董") || n.contains("字画") || n.contains("宝石") || n.contains("晶") ||
                n.contains("符") || n.contains("卷") || n.contains("经") || n.contains("丹") -> "收藏"
            else -> null
        }
        else -> when {
            k == "兵器" -> "武器"
            k == "防具" -> if (n.contains("靴") || n.contains("履") || n.contains("鞋")) "靴子" else "护甲"
            k == "饰物" || k == "信物" ->
                if (n.contains("戒") || n.contains("环") || n.contains("镯")) "戒指" else "饰品"
            n.contains("徽") || n.contains("章") || n.contains("令") || n.contains("牌") -> "徽章"
            n.contains("戒") || n.contains("指环") -> "戒指"
            n.contains("靴") || n.contains("履") || n.contains("鞋") -> "靴子"
            n.contains("甲") || n.contains("盾") || n.contains("盔") || n.contains("铠") || n.contains("袍") -> "护甲"
            n.contains("项链") || n.contains("坠") || n.contains("佩") || n.contains("链") || n.contains("镯") -> "饰品"
            n.contains("剑") || n.contains("刀") || n.contains("枪") || n.contains("矛") || n.contains("弓") ||
                n.contains("弩") || n.contains("戟") || n.contains("棒") || n.contains("棍") || n.contains("锤") ||
                n.contains("鞭") || n.contains("斧") || n.contains("杖") -> "武器"
            else -> null
        }
    }
}

/** 把累计库存分配到 6 个槽 + 剩余物品条（高品阶/新获得的优先上格）。 */
internal fun assignSlots(bag: List<ItemState>, mode: String): Pair<List<Pair<String, ItemState?>>, List<ItemState>> {
    val slots = when (mode) {
        "mystery" -> MYSTERY_SLOTS
        "daily" -> DAILY_SLOTS
        else -> COMBAT_SLOTS
    }
    val remaining = bag.sortedWith(
        compareByDescending<ItemState> { ArchivePalette.gradeTier(it.grade) }.thenByDescending { it.chapter }
    ).toMutableList()
    val out = ArrayList<Pair<String, ItemState?>>(slots.size)
    slots.forEach { slot ->
        val idx = remaining.indexOfFirst { slotOf(it, mode) == slot }
        out.add(if (idx >= 0) slot to remaining.removeAt(idx) else slot to null)
    }
    return out to remaining
}

// ---------------------------------------------------------------------------
// M1 矢量图标（24×24 线稿）
// ---------------------------------------------------------------------------

@Composable
internal fun GlyphIcon(kind: GlyphKind, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        val sw = 1.7f * u
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun px(x: Float) = x * u
        fun p(x: Float, y: Float) = Offset(px(x), px(y))
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(tint, p(x1, y1), p(x2, y2), sw, StrokeCap.Round)
        fun path(close: Boolean = false, build: Path.() -> Unit) {
            val pa = Path().apply(build)
            if (close) pa.close()
            drawPath(pa, tint, style = stroke)
        }
        fun circle(cx: Float, cy: Float, r: Float) = drawCircle(tint, px(r), p(cx, cy), style = stroke)
        fun rrect(l: Float, t: Float, r: Float, b: Float, rad: Float) =
            drawRoundRect(
                tint, topLeft = p(l, t), size = Size(px(r - l), px(b - t)),
                cornerRadius = CornerRadius(px(rad), px(rad)), style = stroke,
            )

        when (kind) {
            GlyphKind.SWORD -> {
                line(14.5f, 17.5f, 3f, 6f); line(3f, 6f, 3f, 3f); line(3f, 3f, 6f, 3f); line(6f, 3f, 17.5f, 14.5f)
                line(13f, 19f, 19f, 13f); line(16f, 16f, 20f, 20f); line(19f, 21f, 21f, 19f)
            }
            GlyphKind.BLADE -> {
                path(close = true) {
                    moveTo(px(5f), px(19f))
                    cubicTo(px(6.5f), px(12f), px(11f), px(6.5f), px(19f), px(4f))
                    lineTo(px(20f), px(5f))
                    cubicTo(px(18f), px(13f), px(12.5f), px(17.5f), px(5f), px(19f))
                }
                line(3.5f, 20.5f, 7f, 17f); line(6f, 15f, 9f, 18f)
            }
            GlyphKind.ARMOR -> {
                path(close = true) {
                    moveTo(px(12f), px(3f)); lineTo(px(19f), px(5.5f)); lineTo(px(19f), px(11f))
                    cubicTo(px(19f), px(16.5f), px(16f), px(19.5f), px(12f), px(21f))
                    cubicTo(px(8f), px(19.5f), px(5f), px(16.5f), px(5f), px(11f))
                    lineTo(px(5f), px(5.5f))
                }
                line(12f, 3f, 12f, 21f)
            }
            GlyphKind.BOOTS -> {
                path(close = true) {
                    moveTo(px(8f), px(3f)); lineTo(px(8f), px(12.5f)); lineTo(px(5.5f), px(16f))
                    lineTo(px(5.5f), px(20f)); lineTo(px(18.5f), px(20f)); lineTo(px(18.5f), px(17.5f))
                    cubicTo(px(18.5f), px(16f), px(17.5f), px(15f), px(16f), px(15f))
                    lineTo(px(12f), px(15f)); lineTo(px(12f), px(3f))
                }
                line(8f, 7f, 12f, 7f)
            }
            GlyphKind.RING -> {
                circle(12f, 15f, 5.6f)
                path(close = true) { moveTo(px(9.3f), px(6.8f)); lineTo(px(12f), px(3.2f)); lineTo(px(14.7f), px(6.8f)) }
                line(9.3f, 6.8f, 14.7f, 6.8f)
            }
            GlyphKind.PENDANT -> {
                path {
                    moveTo(px(4.5f), px(4.5f))
                    cubicTo(px(6.3f), px(9.7f), px(9.5f), px(12.3f), px(12f), px(12.3f))
                    cubicTo(px(14.5f), px(12.3f), px(17.7f), px(9.7f), px(19.5f), px(4.5f))
                }
                path(close = true) {
                    moveTo(px(12f), px(12.3f)); lineTo(px(9.6f), px(15f)); lineTo(px(12f), px(20.2f)); lineTo(px(14.4f), px(15f))
                }
            }
            GlyphKind.PILL -> {
                circle(12f, 15f, 4.8f); circle(12f, 8f, 2.6f); line(12f, 3.2f, 12f, 5.4f)
            }
            GlyphKind.SCROLL -> {
                rrect(5f, 4f, 19f, 20f, 2f)
                line(8f, 8.5f, 16f, 8.5f); line(8f, 12f, 16f, 12f); line(8f, 15.5f, 13f, 15.5f)
            }
            GlyphKind.TOKEN -> {
                rrect(6f, 4f, 18f, 20f, 3f); circle(12f, 10f, 1.8f); line(9.5f, 15f, 14.5f, 15f)
            }
            GlyphKind.FANG -> {
                path(close = true) {
                    moveTo(px(6f), px(4.5f))
                    cubicTo(px(6.4f), px(12.1f), px(9f), px(17.7f), px(12f), px(20f))
                    cubicTo(px(15f), px(17.7f), px(17.6f), px(12.1f), px(18f), px(4.5f))
                    cubicTo(px(16f), px(6.5f), px(14f), px(7.5f), px(12f), px(7.5f))
                    cubicTo(px(10f), px(7.5f), px(8f), px(6.5f), px(6f), px(4.5f))
                }
            }
            GlyphKind.GEM -> {
                path(close = true) {
                    moveTo(px(12f), px(3f)); lineTo(px(19f), px(9f)); lineTo(px(12f), px(21f)); lineTo(px(5f), px(9f))
                }
                line(5f, 9f, 19f, 9f); line(12f, 3f, 9f, 9f); line(12f, 3f, 15f, 9f)
            }
            GlyphKind.PHONE -> {
                rrect(7f, 2.5f, 17f, 21.5f, 2.2f); line(11f, 18.2f, 13f, 18.2f)
            }
            GlyphKind.CAR -> {
                path(close = true) {
                    moveTo(px(3f), px(14f)); lineTo(px(4.8f), px(9.8f)); lineTo(px(8f), px(9.8f))
                    lineTo(px(9.5f), px(6.5f)); lineTo(px(15f), px(6.5f)); lineTo(px(17f), px(9.8f))
                    lineTo(px(20f), px(11f)); lineTo(px(21f), px(14f)); lineTo(px(21f), px(16.5f)); lineTo(px(3f), px(16.5f))
                }
                circle(7.5f, 17.4f, 1.8f); circle(16.5f, 17.4f, 1.8f)
            }
            GlyphKind.HOUSE -> {
                path { moveTo(px(3f), px(11f)); lineTo(px(12f), px(4f)); lineTo(px(21f), px(11f)) }
                path { moveTo(px(5.5f), px(11f)); lineTo(px(5.5f), px(20f)); lineTo(px(18.5f), px(20f)); lineTo(px(18.5f), px(11f)) }
                rrect(10.2f, 14.5f, 13.8f, 20f, 0.6f)
            }
            GlyphKind.DOC -> {
                rrect(6f, 3f, 18f, 21f, 2f)
                line(9f, 8f, 15f, 8f); line(9f, 12f, 15f, 12f); line(9f, 16f, 13f, 16f)
            }
            GlyphKind.KEY -> {
                circle(8f, 8f, 3.5f); line(10.5f, 10.5f, 20f, 20f)
                line(15f, 17.5f, 17.5f, 15f); line(17.5f, 20f, 20f, 17.5f)
            }
            GlyphKind.GIFT -> {
                rrect(4.5f, 10f, 19.5f, 20f, 1.5f)
                path { moveTo(px(4f), px(10f)); lineTo(px(4f), px(7f)); lineTo(px(20f), px(7f)); lineTo(px(20f), px(10f)) }
                line(12f, 7f, 12f, 20f)
                path { moveTo(px(12f), px(7f)); cubicTo(px(9f), px(2f), px(5f), px(4f), px(8f), px(7f)) }
                path { moveTo(px(12f), px(7f)); cubicTo(px(15f), px(2f), px(19f), px(4f), px(16f), px(7f)) }
            }
            GlyphKind.BAG -> {
                rrect(5f, 8f, 19f, 20f, 4f)
                path { moveTo(px(8.5f), px(8f)); cubicTo(px(8.5f), px(3f), px(15.5f), px(3f), px(15.5f), px(8f)) }
                line(9f, 13f, 15f, 13f)
            }
        }
    }
}
