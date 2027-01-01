package io.legado.app.domain.model

import kotlin.math.abs
import kotlin.math.min

/**
 * 伴读档案配色规则（纯代码，无随机数）：
 *  - 全书主题色：主角语义（受控标签）→ 书封/题材兜底（调用方传入）→ 预设色板按书名哈希；
 *  - 人物色：语义定色相带 → 带内按权重错位（最小间距 18°）→ 气质定饱和/明度 → 撞满走明度阶梯；
 *  - 关系外环色：与主角的关系类别（道侣/师徒/同门/亲族/盟友/仇敌/主仆）。
 */
object ArchivePalette {

    /** 受控语义标签 → 色相带（不跨 0° 的写法，避免环绕判断）。 */
    private val BANDS: Map<String, IntRange> = mapOf(
        "火" to 0..35,
        "木" to 110..170,
        "毒" to 80..110,
        "水" to 200..225,
        "冰" to 190..210,
        "剑" to 205..235,
        "雷" to 250..290,
        "暗" to 270..310,
        "魅" to 295..330,
        "风" to 165..190,
        "土" to 25..45,
        "光" to 45..60,
        "阵" to 235..255,
    )

    val SEMANTIC_TOKENS: List<String> = BANDS.keys.toList() + "无"

    /** 把 AI 返回的语义词归一成受控标签；认不出来归 "无"。 */
    fun normalizeSemantic(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return "无"
        if (BANDS.containsKey(t)) return t
        val rules = listOf(
            "火" to listOf("火", "炎", "焰", "丹", "炉"),
            "木" to listOf("木", "农", "医", "药", "草", "植", "林", "藤"),
            "毒" to listOf("毒", "蛊", "瘴"),
            "冰" to listOf("冰", "雪", "霜"),
            "水" to listOf("水", "海", "河", "潮"),
            "剑" to listOf("剑", "刀", "兵", "器", "枪"),
            "雷" to listOf("雷", "电"),
            "暗" to listOf("暗", "魔", "鬼", "魂", "冥", "邪"),
            "魅" to listOf("魅", "妖", "幻", "狐"),
            "风" to listOf("风", "云", "气"),
            "土" to listOf("土", "山", "石", "体修"),
            "光" to listOf("光", "圣", "佛", "阳"),
            "阵" to listOf("阵", "符", "书", "儒"),
        )
        rules.forEach { (token, words) ->
            if (words.any { t.contains(it) }) return token
        }
        return "无"
    }

    fun bandOf(semantic: String): IntRange? = BANDS[semantic.trim()]

    /** 主题色色相：主角语义带中心；无语义时按书名哈希落到 6 套预设。 */
    fun themeHue(semantic: String, seed: String): Int {
        bandOf(normalizeSemantic(semantic))?.let { return center(it) }
        val presets = intArrayOf(205, 8, 228, 340, 42, 28)
        val idx = abs(seed.hashCode()) % presets.size
        return presets[idx]
    }

    fun bandCenter(semantic: String): Int? = bandOf(normalizeSemantic(semantic))?.let { center(it) }

    private fun center(range: IntRange): Int = (range.first + range.last) / 2

    // ------------------------------------------------------------------
    // 气质 → 饱和度/明度（以及无带可用时的兜底色相）
    // ------------------------------------------------------------------

    data class Tone(val sat: Int, val light: Int, val baseHue: Int)

    private val TONES: Map<String, Tone> = mapOf(
        "炽烈" to Tone(64, 46, 12),
        "开朗" to Tone(56, 50, 40),
        "霸气" to Tone(58, 40, 282),
        "冷峻" to Tone(40, 34, 222),
        "沉静" to Tone(42, 36, 190),
        "孤僻" to Tone(34, 32, 250),
        "阴郁" to Tone(32, 34, 268),
        "阴鸷" to Tone(34, 30, 280),
        "温润" to Tone(42, 46, 340),
        "狡黠" to Tone(48, 42, 290),
        "神秘" to Tone(44, 36, 275),
        "洒脱" to Tone(46, 44, 200),
    )

    val TEMPERAMENTS: List<String> = TONES.keys.toList()

    fun normalizeTemperament(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        if (TONES.containsKey(t)) return t
        val rules = listOf(
            "炽烈" to listOf("烈", "热", "刚猛", "火爆"),
            "开朗" to listOf("开朗", "活泼", "爽朗", "乐天"),
            "霸气" to listOf("霸", "傲", "强势"),
            "冷峻" to listOf("冷峻", "冷酷", "高冷", "冷傲"),
            "沉静" to listOf("沉静", "冷静", "沉稳", "内敛"),
            "孤僻" to listOf("孤僻", "孤", "独来独往"),
            "阴郁" to listOf("阴郁", "压抑"),
            "阴鸷" to listOf("阴鸷", "狠", "毒辣", "阴沉"),
            "温润" to listOf("温润", "温柔", "温和", "善良"),
            "狡黠" to listOf("狡黠", "机灵", "机敏", "古灵精怪"),
            "神秘" to listOf("神秘", "深不可测"),
            "洒脱" to listOf("洒脱", "逍遥", "不羁", "随性"),
        )
        rules.forEach { (token, words) ->
            if (words.any { t.contains(it) }) return token
        }
        return ""
    }

    fun tone(temperament: String): Tone = TONES[temperament] ?: Tone(44, 40, 210)

    fun isHot(temperament: String): Boolean = temperament in setOf("炽烈", "开朗", "霸气")
    fun isCold(temperament: String): Boolean = temperament in setOf("冷峻", "沉静", "孤僻", "阴郁", "阴鸷")

    // ------------------------------------------------------------------
    // 关系色
    // ------------------------------------------------------------------

    private val REL_BANDS: Map<String, IntRange> = mapOf(
        "道侣" to 336..350,
        "师徒" to 40..52,
        "师尊" to 40..52,
        "同门" to 205..225,
        "亲族" to 276..292,
        "盟友" to 168..186,
        "仇敌" to 352..359,
        "主仆" to 26..36,
    )

    /** 关系外环 / 关系图边的 ARGB 颜色。 */
    fun relColorArgb(kind: String): Long = when {
        kind.contains("道侣") || kind.contains("夫妻") || kind.contains("情侣") ||
            kind.contains("恋人") || kind.contains("前任") || kind.contains("婚约") || kind.contains("暗恋") -> 0xFFC96A85
        kind.contains("师") -> 0xFFB8860B
        kind.contains("主仆") || kind.contains("主") || kind.contains("仆") || kind.contains("下属") ||
            kind.contains("上司") || kind.contains("老板") || kind.contains("上级") || kind.contains("助理") -> 0xFF8A6E4B
        kind.contains("同门") || kind.contains("同宗") || kind.contains("同学") || kind.contains("校友") -> 0xFF4E7FB5
        kind.contains("亲") || kind.contains("族") || kind.contains("家人") || kind.contains("兄") ||
            kind.contains("姐") || kind.contains("父") || kind.contains("母") -> 0xFF7B5EA7
        kind.contains("同事") || kind.contains("合作") || kind.contains("伙伴") || kind.contains("搭档") ||
            kind.contains("客户") || kind.contains("合伙人") -> 0xFF3E7C9A
        kind.contains("盟") || kind.contains("友") || kind.contains("结义") || kind.contains("闺蜜") -> 0xFF2F8F8A
        kind.contains("仇") || kind.contains("敌") || kind.contains("竞争") || kind.contains("对手") ||
            kind.contains("对立") -> 0xFFB3261E
        else -> 0xFF9A938D
    }

    /** 关系对「核心人物权重」的贡献。 */
    fun relWeight(kind: String): Int = when {
        kind.contains("道侣") || kind.contains("夫妻") || kind.contains("情侣") || kind.contains("恋人") -> 4
        kind.contains("师") -> 4
        kind.contains("仇") || kind.contains("敌") || kind.contains("竞争") || kind.contains("对手") -> 4
        kind.contains("亲") || kind.contains("族") || kind.contains("家人") -> 4
        kind.contains("恩") -> 4
        kind.contains("同门") || kind.contains("同宗") || kind.contains("同学") || kind.contains("盟") ||
            kind.contains("友") || kind.contains("结义") || kind.contains("仆") || kind.contains("同事") ||
            kind.contains("合作") || kind.contains("上司") || kind.contains("下属") || kind.contains("老板") -> 2
        else -> 1
    }

    // ------------------------------------------------------------------
    // 物品品阶（装备/随身面板用）
    // ------------------------------------------------------------------

    val GRADE_NAMES: List<String> = listOf("凡品", "良品", "精良", "史诗", "传说")

    /** 品阶词 → 档位 0..4：凡品 / 良品 / 精良 / 史诗 / 传说；空 = 0，认不出来按良品。 */
    fun gradeTier(raw: String): Int {
        val t = raw.trim()
        if (t.isEmpty()) return 0
        return when {
            t.contains("传说") || t.contains("神话") || t.contains("至宝") || t.contains("天阶") ||
                t.contains("仙") || t.contains("神品") -> 4
            t.contains("史诗") || t.contains("珍稀") || t.contains("地阶") || t.contains("稀有") ||
                t.contains("极品") -> 3
            t.contains("精良") || t.contains("玄阶") || t.contains("高级") || t.contains("优秀") -> 2
            t.contains("良品") || t.contains("黄阶") || t.contains("普通") -> 1
            t.contains("凡") || t.contains("杂物") || t.contains("劣") -> 0
            else -> 1
        }
    }

    private fun relationBand(kind: String): IntRange? {
        if (kind.isBlank()) return null
        REL_BANDS[kind]?.let { return it }
        return REL_BANDS.entries.firstOrNull { kind.contains(it.key) }?.value
    }

    // ------------------------------------------------------------------
    // 色相分配
    // ------------------------------------------------------------------

    private fun hueDist(a: Int, b: Int): Int {
        val d = abs(a - b) % 360
        return min(d, 360 - d)
    }

    private fun hashHue(name: String): Int = abs(name.hashCode() * 31 + 17) % 360

    private fun findSlot(band: IntRange, preferred: Int, used: List<Int>, gap: Int): Int? {
        for (step in 0..60 step 5) {
            for (sign in intArrayOf(1, -1)) {
                val cnd = (preferred + sign * step).coerceIn(0, 359)
                if (cnd !in band) continue
                if (used.all { hueDist(it, cnd) >= gap }) return cnd
            }
        }
        return null
    }

    /**
     * 给所有人物分配颜色。调用前需保证 characters 已带 tier / score / semantic / temperament / relKind。
     * @param themeHue 全书主题色色相（= 主角独占色相，其他人自动避开 ±18°）
     */
    fun assignColors(chars: List<ArchiveCharacter>, themeHue: Int, hero: String): List<ArchiveCharacter> {
        if (chars.isEmpty()) return chars
        val used = ArrayList<Int>(chars.size + 1)
        used.add(themeHue)
        val ordered = chars.sortedWith(
            compareByDescending<ArchiveCharacter> { it.name == hero }
                .thenByDescending { it.tier }
                .thenByDescending { it.score }
                .thenBy { it.firstChapter }
        )
        val result = HashMap<String, ArchiveCharacter>(chars.size)
        var collide = 0
        ordered.forEach { c ->
            if (c.name == hero) {
                val t = tone(c.temperament)
                result[c.name] = c.copy(
                    hue = themeHue,
                    sat = maxOf(t.sat, 56),
                    light = maxOf(t.light, 40).coerceAtMost(50),
                )
                return@forEach
            }
            val t = tone(c.temperament)
            when {
                c.tier >= 2 -> {
                    val band = bandOf(c.semantic)
                        ?: if (c.temperament.isNotBlank()) {
                            val lo = ((t.baseHue - 14 + 360) % 360)
                            if (lo <= t.baseHue + 14 && t.baseHue + 14 <= 359) lo..(t.baseHue + 14) else null
                        } else null
                    val preferred = band?.let { center(it) } ?: hashHue(c.name)
                    var slot = band?.let { findSlot(it, preferred, used, 18) }
                    if (slot == null) {
                        val wide = ((preferred - 24).coerceAtLeast(0))..((preferred + 24).coerceAtMost(359))
                        slot = findSlot(wide, preferred, used, 18)
                    }
                    if (slot == null) slot = band?.let { findSlot(it, preferred, used, 10) }
                    if (slot != null) {
                        used.add(slot)
                        result[c.name] = c.copy(hue = slot, sat = t.sat, light = t.light)
                    } else {
                        collide++
                        val light = if (collide % 2 == 1) minOf(t.light + 12, 62) else maxOf(t.light - 10, 26)
                        result[c.name] = c.copy(hue = preferred, sat = maxOf(t.sat - 8, 24), light = light)
                    }
                }
                c.tier == 1 -> {
                    val band = relationBand(c.relKind) ?: bandOf(c.semantic)
                    val preferred = band?.let { center(it) } ?: hashHue(c.name)
                    val slot = band?.let { findSlot(it, preferred, used, 18) }
                        ?: findSlot(
                            ((preferred - 20).coerceAtLeast(0))..((preferred + 20).coerceAtMost(359)),
                            preferred, used, 18
                        )
                    if (slot != null) {
                        used.add(slot)
                        result[c.name] = c.copy(hue = slot, sat = maxOf(t.sat, 36), light = t.light)
                    } else {
                        result[c.name] = c.copy(hue = preferred, sat = 34, light = 38)
                    }
                }
                else -> {
                    result[c.name] = c.copy(hue = hashHue(c.name), sat = 14, light = 46)
                }
            }
        }
        return chars.map { result[it.name] ?: it }
    }

    /** 主角头像框：按主题语义自动挑一款（0 鎏金 1 烈焰 2 青竹 3 星河 4 雷纹 5 墨印）。 */
    fun autoFrame(semantic: String): Int = when (normalizeSemantic(semantic)) {
        "火" -> 1
        "木" -> 2
        "雷" -> 4
        "剑", "水", "冰", "风" -> 3
        "暗", "魅" -> 3
        else -> 0
    }
}
