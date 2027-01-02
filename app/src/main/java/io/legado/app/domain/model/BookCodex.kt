package io.legado.app.domain.model

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 书级设定集「阁」（藏经阁 / 异能阁 / 法师塔 / 灰雾之上 / 灵兽谱 / 轮回手册 …）。
 *
 * 与人物档案（BookArchive）并列：档案记「谁变了」，设定集记「书里出现过什么体系与词条」。
 *  - 词条 [CodexEntry]：功法 / 异能 / 法术 / 途径 / 灵兽 / 副本 / 规则 / 强化 / 怪物 …
 *  - 体系 [CodexSystem] + 书架 [CodexShelf]：题材自适应命名，模型可识别，代码按词表兜底
 *  - 分组与关系：`group`（相邻途径组 / 门派 / 属性系）+ `relations`（相邻可互换 / 进化 / 前置 …）
 *
 * 存储复用 ai_artifacts：块抽取 codex_delta / 补全 codex_enrich / 终稿 codex_final。
 */
data class BookCodex(
    val system: CodexSystem = CodexSystem(),
    val shelves: List<CodexShelf> = emptyList(),
    val entries: List<CodexEntry> = emptyList(),
    val analyzedTo: Int = 0,
    val totalChapters: Int = 0,
    val updatedAt: Long = 0L,
) {
    /** 设置页签 / 页头显示的主阁名（如「藏经阁」「灰雾之上」）。 */
    val mainShelfName: String
        get() = system.shelfName.ifBlank { shelves.firstOrNull()?.name ?: "藏经阁" }

    fun shelfOf(id: String): CodexShelf? = shelves.firstOrNull { it.id == id }

    fun entriesOf(shelfId: String): List<CodexEntry> = entries.filter { it.shelf == shelfId }

    fun shelvesWithEntries(): List<CodexShelf> = shelves.filter { s -> entries.any { it.shelf == s.id } }

    fun toJson(): String = JsonObject().apply {
        add("sys", system.toJson())
        add("shelves", JsonArray().apply { shelves.forEach { add(it.toJson()) } })
        add("lib", JsonArray().apply { entries.forEach { add(it.toJson()) } })
        addProperty("at", analyzedTo)
        addProperty("tot", totalChapters)
        addProperty("ts", updatedAt)
    }.toString()

    companion object {
        fun fromJson(text: String): BookCodex? {
            val root = runCatching { JsonParser.parseString(text.trim()) }.getOrNull()
                ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            val sys = root.objOf("sys")?.let { CodexSystem.fromJson(it) } ?: CodexSystem()
            val shelves = root.arrOf("shelves").mapNotNull { el ->
                el.takeIf { it.isJsonObject }?.asJsonObject?.let { CodexShelf.fromJson(it) }
            }
            val entries = root.arrOf("lib").mapNotNull { el ->
                el.takeIf { it.isJsonObject }?.asJsonObject?.let { CodexEntry.fromJson(it) }
            }
            if (entries.isEmpty() && shelves.isEmpty() && sys.type == "other" && sys.name.isBlank()) return null
            return BookCodex(
                system = sys,
                shelves = shelves,
                entries = entries,
                analyzedTo = root.intOf("at"),
                totalChapters = root.intOf("tot"),
                updatedAt = root.longOf("ts"),
            )
        }
    }
}

data class CodexSystem(
    /** xiuxian 修仙 / power 异能 / magic 魔法 / pathway 途径（诡秘型） / pet 御兽宠物 / infinite 无限流 / martial 武道 / system 系统流 / other 综合 */
    val type: String = "other",
    val name: String = "",
    val shelfName: String = "",
    /** 阶梯叫法：境界 / 阶位 / 法术位 / 序列 / 等阶 / 难度 */
    val ladder: String = "",
    val note: String = "",
    /** 命中的题材模板 id（CodexTemplates.byId），如 pet_pokemon / xianxia_xiuzhen。 */
    val template: String = "",
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("t", type)
        if (name.isNotBlank()) addProperty("n", name)
        if (shelfName.isNotBlank()) addProperty("shelf", shelfName)
        if (ladder.isNotBlank()) addProperty("ladder", ladder)
        if (note.isNotBlank()) addProperty("note", note)
        if (template.isNotBlank()) addProperty("tpl", template)
    }

    companion object {
        fun fromJson(o: JsonObject) = CodexSystem(
            type = o.strOf("t").ifBlank { "other" },
            name = o.strOf("n"),
            shelfName = o.strOf("shelf"),
            ladder = o.strOf("ladder"),
            note = o.strOf("note"),
            template = o.strOf("tpl"),
        )
    }
}

data class CodexShelf(
    /** gongfa / yineng / fashu / tujing / lingshou / shijie / guize / qianghua / guaiwu / other */
    val id: String = "gongfa",
    val name: String = "",
    val unit: String = "",
    val order: Int = 0,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("id", id)
        addProperty("n", name)
        addProperty("u", unit)
        addProperty("o", order)
    }

    companion object {
        fun fromJson(o: JsonObject) = CodexShelf(
            id = o.strOf("id").ifBlank { "other" },
            name = o.strOf("n"),
            unit = o.strOf("u"),
            order = o.intOf("o"),
        )
    }
}

data class CodexEntry(
    val shelf: String = "",
    val name: String = "",
    val aliases: List<String> = emptyList(),
    /** 品阶 / 属性 / 系别 / 分类，如「天阶」「雷系」「序列途径」「史诗」 */
    val category: String = "",
    val summary: String = "",
    val abilities: List<CodexAbility> = emptyList(),
    val tiers: List<CodexTier> = emptyList(),
    /** 能修炼到哪一步 / 最高上限 */
    val ceiling: String = "",
    /** 修炼 / 学习 / 使用条件与代价 */
    val requirement: String = "",
    val extras: List<CodexExtra> = emptyList(),
    val relations: List<CodexRelation> = emptyList(),
    val firstChapter: Int = 0,
    val chapters: List<Int> = emptyList(),
    /** 谁习得 / 持有 / 契约 / 兑换（人物档案的功法自动回填到此处） */
    val people: List<CodexPerson> = emptyList(),
    /** 所属分组：相邻途径组 / 门派 / 学派 / 属性系 */
    val group: String = "",
) {
    /** 稳定的词条标识（书架 + 归一化名）。 */
    val key: String get() = "$shelf|${name.trim()}"

    /** 多行展示用：能力 / 阶梯之外，还能一眼看出的题材字段。 */
    fun hasBody(): Boolean = summary.isNotBlank() || abilities.isNotEmpty() || tiers.isNotEmpty() ||
        ceiling.isNotBlank() || requirement.isNotBlank() || extras.isNotEmpty() || relations.isNotEmpty() || people.isNotEmpty()

    fun toJson(): JsonObject = JsonObject().apply {
        if (shelf.isNotBlank()) addProperty("sh", shelf)
        addProperty("n", name)
        if (aliases.isNotEmpty()) add("aka", JsonArray().apply { aliases.forEach { add(it) } })
        if (category.isNotBlank()) addProperty("cat", category)
        if (summary.isNotBlank()) addProperty("sum", summary)
        if (abilities.isNotEmpty()) add("ab", JsonArray().apply { abilities.forEach { add(it.toJson()) } })
        if (tiers.isNotEmpty()) add("tiers", JsonArray().apply { tiers.forEach { add(it.toJson()) } })
        if (ceiling.isNotBlank()) addProperty("ceil", ceiling)
        if (requirement.isNotBlank()) addProperty("req", requirement)
        if (extras.isNotEmpty()) add("ex", JsonArray().apply { extras.forEach { add(it.toJson()) } })
        if (relations.isNotEmpty()) add("rel", JsonArray().apply { relations.forEach { add(it.toJson()) } })
        if (firstChapter > 0) addProperty("fc", firstChapter)
        if (chapters.isNotEmpty()) add("chs", JsonArray().apply { chapters.forEach { add(it) } })
        if (people.isNotEmpty()) add("ppl", JsonArray().apply { people.forEach { add(it.toJson()) } })
        if (group.isNotBlank()) addProperty("grp", group)
    }

    companion object {
        fun fromJson(o: JsonObject): CodexEntry {
            val abilities = ArrayList<CodexAbility>()
            o.arrOf("ab").forEach { el ->
                val a = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val n = a.strOf("n")
                if (n.isBlank()) return@forEach
                abilities.add(CodexAbility(n, a.strOf("e"), a.strOf("k")))
            }
            val tiers = ArrayList<CodexTier>()
            o.arrOf("tiers").forEach { el ->
                val t = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val l = t.strOf("l")
                if (l.isBlank()) return@forEach
                tiers.add(CodexTier(l, t.strOf("n"), t.strOf("e")))
            }
            val extras = ArrayList<CodexExtra>()
            o.get("ex")?.let { ex ->
                if (ex.isJsonArray) {
                    ex.asJsonArray.forEach { el ->
                        val x = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                        val k = x.strOf("k")
                        val v = x.strOf("v")
                        if (k.isNotBlank() && v.isNotBlank()) extras.add(CodexExtra(k, v))
                    }
                } else if (ex.isJsonObject) {
                    ex.asJsonObject.entrySet().forEach { (k, v) ->
                        val value = v.takeIf { it.isJsonPrimitive }?.asString.orEmpty().trim()
                        if (k.isNotBlank() && value.isNotBlank()) extras.add(CodexExtra(k, value))
                    }
                }
            }
            val relations = ArrayList<CodexRelation>()
            o.arrOf("rel").forEach { el ->
                val r = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val type = r.strOf("t")
                val target = r.strOf("to").ifBlank { r.strOf("target") }
                if (type.isNotBlank() && target.isNotBlank()) {
                    relations.add(CodexRelation(type, target, r.strOf("note")))
                }
            }
            val people = ArrayList<CodexPerson>()
            o.arrOf("ppl").forEach { el ->
                val p = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val who = p.strOf("w").ifBlank { p.strOf("who") }
                if (who.isBlank()) return@forEach
                people.add(
                    CodexPerson(
                        who = who,
                        role = p.strOf("r").ifBlank { p.strOf("role") }.ifBlank { "习得" },
                        level = p.strOf("lv"),
                        chapter = p.intOf("c"),
                    )
                )
            }
            return CodexEntry(
                shelf = o.strOf("sh"),
                name = o.strOf("n"),
                aliases = o.strArrOf("aka"),
                category = o.strOf("cat"),
                summary = o.strOf("sum"),
                abilities = abilities,
                tiers = tiers,
                ceiling = o.strOf("ceil"),
                requirement = o.strOf("req"),
                extras = extras,
                relations = relations,
                firstChapter = o.intOf("fc"),
                chapters = o.intArrOf("chs"),
                people = people,
                group = o.strOf("grp"),
            )
        }
    }
}

data class CodexAbility(
    val name: String = "",
    val effect: String = "",
    val cost: String = "",
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("n", name)
        if (effect.isNotBlank()) addProperty("e", effect)
        if (cost.isNotBlank()) addProperty("k", cost)
    }
}

data class CodexTier(
    /** 层 / 阶 / 序列 / 阶段，如「第一层」「序列9」「幼年期」 */
    val level: String = "",
    val name: String = "",
    val effect: String = "",
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("l", level)
        if (name.isNotBlank()) addProperty("n", name)
        if (effect.isNotBlank()) addProperty("e", effect)
    }
}

data class CodexExtra(
    val label: String = "",
    val value: String = "",
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("k", label)
        addProperty("v", value)
    }
}

data class CodexRelation(
    /** 前置 / 进阶 / 进化 / 相邻可互换 / 克制 / 同源 / 分支 / 所属 / 上下位 / 其他 */
    val type: String = "",
    val target: String = "",
    val note: String = "",
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("t", type)
        addProperty("to", target)
        if (note.isNotBlank()) addProperty("note", note)
    }
}

data class CodexPerson(
    val who: String = "",
    /** 习得 / 持有 / 契约 / 兑换 / 掌握 / 创造 */
    val role: String = "习得",
    val level: String = "",
    val chapter: Int = 0,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("w", who)
        if (role.isNotBlank()) addProperty("r", role)
        if (level.isNotBlank()) addProperty("lv", level)
        if (chapter > 0) addProperty("c", chapter)
    }
}

/**
 * 题材自适应词表与预设书架：
 * 模型判定不准时由这里兜底；书名/正文异类时也不会凭空造出「阁」。
 */
object CodexPresets {
    const val T_GONGFA = "gongfa"
    const val T_YINENG = "yineng"
    const val T_FASHU = "fashu"
    const val T_TUJING = "tujing"
    const val T_LINGSHOU = "lingshou"
    const val T_SHIJIE = "shijie"
    const val T_GUIZE = "guize"
    const val T_QIANGHUA = "qianghua"
    const val T_GUAIWU = "guaiwu"
    const val T_OTHER = "other"
    const val T_JINENG = "jineng"
    const val T_DAOJU = "daoju"
    const val T_DANYAO = "danyao"
    const val T_FABAO = "fabao"

    val SHELF_IDS = listOf(
        "gongfa", "yineng", "fashu", "tujing", "lingshou", "jineng", "daoju",
        "danyao", "fabao", "shijie", "guize", "qianghua", "guaiwu", "other",
    )

    private val SHELF_NAME = mapOf(
        T_GONGFA to "藏经阁",
        T_YINENG to "异能阁",
        T_FASHU to "法师塔",
        T_TUJING to "灰雾之上",
        T_LINGSHOU to "灵兽谱",
        T_SHIJIE to "世界志",
        T_GUIZE to "规则录",
        T_QIANGHUA to "强化谱",
        T_GUAIWU to "怪物志",
        T_OTHER to "设定阁",
        T_JINENG to "技能库",
        T_DAOJU to "道具库",
        T_DANYAO to "丹药房",
        T_FABAO to "法宝库",
    )

    private val SHELF_UNIT = mapOf(
        T_GONGFA to "功法",
        T_YINENG to "异能",
        T_FASHU to "法术",
        T_TUJING to "途径",
        T_LINGSHOU to "灵兽",
        T_SHIJIE to "副本",
        T_GUIZE to "规则",
        T_QIANGHUA to "强化",
        T_GUAIWU to "怪物",
        T_OTHER to "设定",
        T_JINENG to "技能",
        T_DAOJU to "道具",
        T_DANYAO to "丹药",
        T_FABAO to "法宝",
    )

    val TYPE_LABEL = mapOf(
        "xiuxian" to "修仙",
        "power" to "异能",
        "magic" to "魔法",
        "pathway" to "途径",
        "pet" to "御兽",
        "infinite" to "无限流",
        "martial" to "武道",
        "system" to "系统",
        "other" to "综合",
    )

    private val TYPE_SHELF_TITLE = mapOf(
        "xiuxian" to "藏经阁",
        "power" to "异能阁",
        "magic" to "法师塔",
        "pathway" to "灰雾之上",
        "pet" to "灵兽谱",
        "infinite" to "轮回手册",
        "martial" to "武库",
        "system" to "系统面板",
        "other" to "设定阁",
    )

    private val SHELF_SYNONYMS: List<Pair<String, List<String>>> = listOf(
        T_JINENG to listOf("技能", "招式", "绝招", "技能书", "学习器", "技能机器", "技能库"),
        T_DANYAO to listOf("丹药", "丹方", "药方", "灵药", "草药", "丹经"),
        T_FABAO to listOf("法宝", "法器", "灵器", "飞剑", "符箓", "阵盘", "阵旗", "神兵", "兵器", "法宝库"),
        T_DAOJU to listOf("道具", "物品", "装备", "材料", "矿石", "树果", "进化石", "药剂", "道具库", "封印物", "能量方块"),
        T_TUJING to listOf("途径", "序列", "非凡", "魔药", "灰雾"),
        T_LINGSHOU to listOf("灵兽", "宠物", "御兽", "精灵", "宝可梦", "妖兽", "驯兽", "召唤兽", "战兽", "兽"),
        T_SHIJIE to listOf("副本", "世界", "秘境", "位面", "轮回", "场景", "关卡", "地图"),
        T_GUIZE to listOf("规则", "禁忌", "怪谈", "守则", "诅咒", "条例"),
        T_GUAIWU to listOf("怪物", "诡异", "鬼怪", "BOSS", "boss", "魔物", "丧尸", "异物", "畸变"),
        T_QIANGHUA to listOf("强化", "血统", "兑换", "天赋", "属性", "能力强化", "基因", "改造", "商店"),
        T_YINENG to listOf("异能", "超能", "超能力", "觉醒", "神通"),
        T_FASHU to listOf("法术", "魔法", "巫术", "咒语", "法咒", "奥术", "奇迹", "神术"),
        T_GONGFA to listOf("功法", "武技", "武功", "秘籍", "心法", "剑诀", "神通", "仙法", "真诀", "斗技", "战技", "武魂技", "功法秘籍"),
    )

    fun normalizeType(raw: String): String {
        val t = raw.trim().lowercase()
        if (t.isEmpty()) return "other"
        if (t in TYPE_LABEL.keys) return t
        return when {
            hasAny(t, listOf("诡秘", "途径", "序列", "非凡", "魔药", "克苏鲁", "灰雾")) -> "pathway"
            hasAny(t, listOf("御兽", "宠物", "宝可梦", "精灵", "灵兽", "驯兽", "召唤兽")) -> "pet"
            hasAny(t, listOf("无限", "副本", "轮回", "主神", "规则怪谈", "怪谈", "惊悚", "逃生", "末世")) -> "infinite"
            hasAny(t, listOf("魔法", "法师", "巫师", "术士", "奥术", "法术", "西幻")) -> "magic"
            hasAny(t, listOf("异能", "超能", "觉醒", "血脉", "变异", "英雄")) -> "power"
            hasAny(t, listOf("武道", "武侠", "斗气", "魂师", "魂力", "格斗", "国术")) -> "martial"
            hasAny(t, listOf("系统")) -> "system"
            hasAny(t, listOf("修仙", "修真", "仙侠", "玄幻", "灵气", "筑基", "金丹", "元婴", "练气", "炼气", "宗门", "飞升")) -> "xiuxian"
            else -> "other"
        }
    }

    fun normalizeShelf(raw: String): String {
        val k = raw.trim().lowercase()
        if (k.isEmpty()) return ""
        if (k in SHELF_IDS) return k
        SHELF_SYNONYMS.forEach { (id, words) -> if (hasAny(k, words)) return id }
        return ""
    }

    fun shelfName(id: String): String = SHELF_NAME[id] ?: "设定阁"

    fun shelfUnit(id: String): String = SHELF_UNIT[id] ?: "设定"

    fun typeLabel(type: String): String = TYPE_LABEL[type] ?: "综合"

    fun defaultShelfTitle(type: String): String = TYPE_SHELF_TITLE[type] ?: "设定阁"

    /** 阶梯叫法兜底：境界 / 序列 / 阶段 / 难度 / 等级 / 阶位。 */
    fun defaultLadder(type: String): String = when (type) {
        "xiuxian", "martial" -> "境界"
        "pathway" -> "序列"
        "pet" -> "阶段"
        "infinite" -> "难度"
        "system" -> "等级"
        else -> "阶位"
    }

    fun makeShelf(id: String, order: Int, name: String = "", unit: String = ""): CodexShelf =
        CodexShelf(
            id = id,
            name = name.ifBlank { shelfName(id) },
            unit = unit.ifBlank { shelfUnit(id) },
            order = order,
        )

    fun defaultShelves(type: String): List<CodexShelf> = when (type) {
        "xiuxian" -> listOf(makeShelf(T_GONGFA, 0))
        "martial" -> listOf(makeShelf(T_GONGFA, 0, name = "武库", unit = "武学"))
        "power" -> listOf(makeShelf(T_YINENG, 0))
        "magic" -> listOf(makeShelf(T_FASHU, 0))
        "pathway" -> listOf(makeShelf(T_TUJING, 0))
        "pet" -> listOf(makeShelf(T_LINGSHOU, 0))
        "infinite" -> listOf(
            makeShelf(T_SHIJIE, 0),
            makeShelf(T_GUIZE, 1),
            makeShelf(T_QIANGHUA, 2),
            makeShelf(T_GUAIWU, 3),
        )
        "system" -> listOf(makeShelf(T_QIANGHUA, 0, name = "系统面板", unit = "兑换"))
        else -> listOf(makeShelf(T_OTHER, 0))
    }

    /** 由书架 id 反推体系类型（模型没给 type 时兜底）。 */
    fun typeFromShelves(ids: Collection<String>): String {
        val set = ids.toSet()
        return when {
            T_TUJING in set -> "pathway"
            T_LINGSHOU in set -> "pet"
            T_SHIJIE in set || T_GUIZE in set -> "infinite"
            T_YINENG in set -> "power"
            T_FASHU in set -> "magic"
            T_GONGFA in set -> "xiuxian"
            T_QIANGHUA in set -> "system"
            else -> "other"
        }
    }

    private fun hasAny(text: String, words: List<String>): Boolean = words.any { text.contains(it.lowercase()) }
}

// ---------------------------------------------------------------------------
// JSON helpers（本文件私有）
// ---------------------------------------------------------------------------

private fun JsonObject.strOf(key: String): String {
    val el = get(key) ?: return ""
    if (el.isJsonNull) return ""
    return runCatching { el.asString }.getOrDefault("").trim()
}

private fun JsonObject.intOf(key: String): Int {
    val el = get(key) ?: return 0
    if (el.isJsonNull) return 0
    return runCatching { el.asInt }.getOrDefault(0)
}

private fun JsonObject.longOf(key: String): Long {
    val el = get(key) ?: return 0L
    if (el.isJsonNull) return 0L
    return runCatching { el.asLong }.getOrDefault(0L)
}

private fun JsonObject.objOf(key: String): JsonObject? =
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject

private fun JsonObject.arrOf(key: String): List<JsonElement> {
    val el = get(key) ?: return emptyList()
    if (!el.isJsonArray) return emptyList()
    return runCatching { el.asJsonArray.toList() }.getOrDefault(emptyList())
}

private fun JsonObject.strArrOf(key: String): List<String> {
    val el = get(key) ?: return emptyList()
    if (!el.isJsonArray) {
        if (el.isJsonPrimitive) {
            val s = runCatching { el.asString }.getOrDefault("").trim()
            return if (s.isBlank()) emptyList() else s.split("、", ",", "，", "/").map { it.trim() }.filter { it.isNotEmpty() }
        }
        return emptyList()
    }
    return runCatching {
        el.asJsonArray.mapNotNull { item ->
            item.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asString }.getOrNull() }?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
    }.getOrDefault(emptyList())
}

private fun JsonObject.intArrOf(key: String): List<Int> {
    val el = get(key) ?: return emptyList()
    if (!el.isJsonArray) return emptyList()
    return runCatching {
        el.asJsonArray.mapNotNull { item ->
            item.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }
        }
    }.getOrDefault(emptyList())
}
