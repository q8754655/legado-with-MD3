package io.legado.app.domain.model

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 伴读档案（边读边总结）。
 *
 * 数据分两层：
 *  - [ArchiveDelta]：每 10 章一块的抽取结果（增量，块级缓存，断点续跑）
 *  - [BookArchive]：由全部块结果在代码层聚合出来的档案（阶段 / 人物 / 关系 / 时间线），页面直接读它
 *
 * 设计要点：阶段归属、人物状态（境界/功法/物品/关系）全部由代码折叠 delta 得到，不让模型整编，避免信息被压掉。
 */
data class BookArchive(
    val theme: ArchiveTheme = ArchiveTheme(),
    val analyzedTo: Int = 0,
    val totalChapters: Int = 0,
    val stages: List<ArchiveStage> = emptyList(),
    val characters: List<ArchiveCharacter> = emptyList(),
    val relations: List<ArchiveRelation> = emptyList(),
    val events: List<ArchiveEvent> = emptyList(),
    /** 正文过短被跳过的区间（如「第 1–10 章」，疑似预览残章，未调 AI） */
    val shortBlocks: List<String> = emptyList(),
) {
    val protagonist: ArchiveCharacter?
        get() = characters.firstOrNull { it.name == theme.protagonist }
            ?: characters.firstOrNull { it.tier >= 2 }

    fun stageIndexOf(chapter: Int): Int {
        if (stages.isEmpty()) return 0
        val i = stages.indexOfLast { chapter >= it.from }
        return if (i < 0) 0 else i
    }

    fun eventsOfStage(stageIdx: Int): List<ArchiveEvent> =
        events.filter { it.stage == stageIdx }

    fun eventsOf(name: String): List<ArchiveEvent> =
        events.filter { it.people.contains(name) }

    /** 某人物截至指定阶段的状态（该阶段没有变化则沿用之前最近的一阶段）。 */
    fun stateOf(character: ArchiveCharacter, stageIdx: Int): StageState? =
        character.states.lastOrNull { it.stage <= stageIdx } ?: character.states.firstOrNull()

    /** 指定阶段仍然有效（或在该阶段仍存在）的关系。 */
    fun activeRelations(stageIdx: Int): List<ArchiveRelation> {
        val stage = stages.getOrNull(stageIdx) ?: return relations.filter { it.active }
        return relations.filter { r ->
            r.since <= stage.to && (r.active || r.until > stage.to || r.until == 0)
        }
    }

    /** 指定阶段结束时的两两关系（无则 null）。 */
    fun relationBetween(a: String, b: String, stageIdx: Int): ArchiveRelation? {
        val stage = stages.getOrNull(stageIdx) ?: stages.lastOrNull()
        val end = stage?.to ?: analyzedTo
        return relations.firstOrNull { rel ->
            ((rel.a == a && rel.b == b) || (rel.a == b && rel.b == a)) && rel.since <= end
        }
    }

    fun toJson(): String = JsonObject().apply {
        add("th", theme.toJson())
        addProperty("at", analyzedTo)
        addProperty("tot", totalChapters)
        add("st", JsonArray().apply { stages.forEach { add(it.toJson()) } })
        add("ch", JsonArray().apply { characters.forEach { add(it.toJson()) } })
        add("rel", JsonArray().apply { relations.forEach { add(it.toJson()) } })
        add("ev", JsonArray().apply { events.forEach { add(it.toJson()) } })
        if (shortBlocks.isNotEmpty()) add("sk", JsonArray().apply { shortBlocks.forEach { add(it) } })
    }.toString()

    companion object {
        fun fromJson(text: String): BookArchive? {
            val root = runCatching { JsonParser.parseString(text.trim()) }.getOrNull()
                ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            val theme = root.get("th")?.takeIf { it.isJsonObject }?.asJsonObject?.let { ArchiveTheme.fromJson(it) }
                ?: ArchiveTheme()
            val stages = ArrayList<ArchiveStage>()
            root.arr("st").forEach { el ->
                val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                stages.add(ArchiveStage(o.i("i"), o.s("n"), o.i("f"), o.i("t"), o.bo("o")))
            }
            val chars = ArrayList<ArchiveCharacter>()
            root.arr("ch").forEach { el ->
                val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                chars.add(ArchiveCharacter.fromJson(o))
            }
            val rels = ArrayList<ArchiveRelation>()
            root.arr("rel").forEach { el ->
                val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                rels.add(ArchiveRelation.fromJson(o))
            }
            val events = ArrayList<ArchiveEvent>()
            root.arr("ev").forEach { el ->
                val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                events.add(ArchiveEvent.fromJson(o))
            }
            if (stages.isEmpty() && chars.isEmpty() && events.isEmpty()) return null
            return BookArchive(
                theme = theme,
                analyzedTo = root.i("at"),
                totalChapters = root.i("tot"),
                stages = stages,
                characters = chars,
                relations = rels,
                events = events,
                shortBlocks = root.strArr("sk"),
            )
        }
    }
}

data class ArchiveTheme(
    val hue: Int = 222,
    val semantic: String = "",
    val protagonist: String = "",
    val source: String = "fallback",
    /** 题材面板：combat = 战斗文（境界/功法/装备栏）；daily = 都市/日常（身份/本事/随身面板）；mystery = 悬疑/无限流（身份/技能/线索面板） */
    val mode: String = "combat",
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("h", hue)
        addProperty("sem", semantic)
        addProperty("hero", protagonist)
        addProperty("src", source)
        addProperty("md", mode)
    }

    companion object {
        fun fromJson(o: JsonObject) = ArchiveTheme(
            hue = o.i("h").let { if (it <= 0) 222 else it % 360 },
            semantic = o.s("sem"),
            protagonist = o.s("hero"),
            source = o.s("src"),
            mode = o.s("md").ifBlank { "combat" },
        )
    }
}

data class ArchiveStage(
    val index: Int = 0,
    val name: String = "",
    val from: Int = 0,
    val to: Int = 0,
    val open: Boolean = false,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("i", index)
        addProperty("n", name)
        addProperty("f", from)
        addProperty("t", to)
        addProperty("o", open)
    }
}

data class TechState(
    val name: String = "",
    val level: String = "",
    val prevLevel: String = "",
    val chapter: Int = 0,
    /** 功法/本事介绍（效果、特点），最多约 40 字 */
    val detail: String = "",
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("n", name)
        addProperty("lv", level)
        addProperty("pv", prevLevel)
        addProperty("c", chapter)
        if (detail.isNotBlank()) addProperty("d", detail)
    }

    companion object {
        fun fromJson(o: JsonObject) = TechState(o.s("n"), o.s("lv"), o.s("pv"), o.i("c"), o.s("d"))
    }
}

data class ItemState(
    val name: String = "",
    val kind: String = "",
    val act: String = "得",
    val chapter: Int = 0,
    val note: String = "",
    /** 品阶：凡品 / 良品 / 精良 / 史诗 / 传说（可空） */
    val grade: String = "",
    /** 物品详细介绍（用途、来历、效果），最多约 60 字 */
    val detail: String = "",
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("n", name)
        addProperty("k", kind)
        addProperty("a", act)
        addProperty("c", chapter)
        if (note.isNotBlank()) addProperty("note", note)
        if (grade.isNotBlank()) addProperty("g", grade)
        if (detail.isNotBlank()) addProperty("d", detail)
    }

    companion object {
        fun fromJson(o: JsonObject) = ItemState(
            o.s("n"), o.s("k"), o.s("a").ifBlank { "得" }, o.i("c"), o.s("note"), o.s("g"), o.s("d"),
        )
    }
}

data class RelChange(
    val other: String = "",
    val kind: String = "",
    val change: String = "新",
    val chapter: Int = 0,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("o", other)
        addProperty("k", kind)
        addProperty("s", change)
        addProperty("c", chapter)
    }

    companion object {
        fun fromJson(o: JsonObject) = RelChange(o.s("o"), o.s("k"), o.s("s").ifBlank { "新" }, o.i("c"))
    }
}

/** 某人物在某个阶段结束时的快照。 */
data class StageState(
    val stage: Int = 0,
    val identity: String = "",
    val realm: String = "",
    val realmChapter: Int = 0,
    val techs: List<TechState> = emptyList(),
    /** 本阶段发生变动的物品（得/失/送/毁） */
    val items: List<ItemState> = emptyList(),
    val rels: List<RelChange> = emptyList(),
    /** 截至本阶段结束仍持有的全部物品（累计库存，供装备/随身面板用） */
    val bag: List<ItemState> = emptyList(),
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("st", stage)
        if (identity.isNotBlank()) addProperty("id", identity)
        if (realm.isNotBlank()) addProperty("rm", realm)
        if (realmChapter > 0) addProperty("rc", realmChapter)
        add("tech", JsonArray().apply { techs.forEach { add(it.toJson()) } })
        add("item", JsonArray().apply { items.forEach { add(it.toJson()) } })
        add("rel", JsonArray().apply { rels.forEach { add(it.toJson()) } })
        if (bag.isNotEmpty()) add("bag", JsonArray().apply { bag.forEach { add(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JsonObject) = StageState(
            stage = o.i("st"),
            identity = o.s("id"),
            realm = o.s("rm"),
            realmChapter = o.i("rc"),
            techs = o.arr("tech").mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.let { TechState.fromJson(it) } },
            items = o.arr("item").mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.let { ItemState.fromJson(it) } },
            rels = o.arr("rel").mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.let { RelChange.fromJson(it) } },
            bag = o.arr("bag").mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.let { ItemState.fromJson(it) } },
        )
    }
}

data class ArchiveCharacter(
    val name: String = "",
    val role: String = "",
    /** 2 核心 / 1 重点 / 0 其他（路人） */
    val tier: Int = 0,
    val semantic: String = "",
    val temperament: String = "",
    val oneLine: String = "",
    val imp: Int = 0,
    val hue: Int = 0,
    val sat: Int = 40,
    val light: Int = 40,
    /** 与主角的关系类别（头像外环色） */
    val relKind: String = "",
    val firstChapter: Int = 0,
    val score: Int = 0,
    val states: List<StageState> = emptyList(),
) {
    fun stateAt(stageIdx: Int): StageState? =
        states.lastOrNull { it.stage <= stageIdx } ?: states.firstOrNull()

    fun firstStageIndex(): Int = states.firstOrNull()?.stage ?: 0

    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("n", name)
        if (role.isNotBlank()) addProperty("rl", role)
        addProperty("tr", tier)
        if (semantic.isNotBlank()) addProperty("sem", semantic)
        if (temperament.isNotBlank()) addProperty("tem", temperament)
        if (oneLine.isNotBlank()) addProperty("ol", oneLine)
        addProperty("imp", imp)
        addProperty("h", hue)
        addProperty("s", sat)
        addProperty("l", light)
        if (relKind.isNotBlank()) addProperty("rk", relKind)
        addProperty("fc", firstChapter)
        addProperty("sc", score)
        add("sts", JsonArray().apply { states.forEach { add(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JsonObject) = ArchiveCharacter(
            name = o.s("n"),
            role = o.s("rl"),
            tier = o.i("tr"),
            semantic = o.s("sem"),
            temperament = o.s("tem"),
            oneLine = o.s("ol"),
            imp = o.i("imp"),
            hue = o.i("h"),
            sat = o.i("s").let { if (it <= 0) 40 else it },
            light = o.i("l").let { if (it <= 0) 40 else it },
            relKind = o.s("rk"),
            firstChapter = o.i("fc"),
            score = o.i("sc"),
            states = o.arr("sts").mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.let { p -> StageState.fromJson(p) } },
        )
    }
}

data class ArchiveEvent(
    val chapter: Int = 0,
    val type: String = "",
    val people: List<String> = emptyList(),
    val text: String = "",
    val backfill: Boolean = false,
    val reveal: Int = 0,
    val stage: Int = 0,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("c", chapter)
        if (type.isNotBlank()) addProperty("ty", type)
        add("p", JsonArray().apply { people.forEach { add(it) } })
        addProperty("x", text)
        if (backfill) {
            addProperty("b", true)
            addProperty("rv", reveal)
        }
        addProperty("stg", stage)
    }

    companion object {
        fun fromJson(o: JsonObject) = ArchiveEvent(
            chapter = o.i("c"),
            type = o.s("ty"),
            people = o.strArr("p"),
            text = o.s("x"),
            backfill = o.bo("b"),
            reveal = o.i("rv"),
            stage = o.i("stg"),
        )
    }
}

data class ArchiveRelation(
    val a: String = "",
    val b: String = "",
    val kind: String = "",
    val note: String = "",
    val since: Int = 0,
    val until: Int = 0,
    val active: Boolean = true,
    val stage: Int = 0,
) {
    fun other(name: String): String = if (name == a) b else a

    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("a", a)
        addProperty("b", b)
        addProperty("k", kind)
        if (note.isNotBlank()) addProperty("n", note)
        addProperty("s", since)
        addProperty("u", until)
        addProperty("ac", active)
        addProperty("stg", stage)
    }

    companion object {
        fun fromJson(o: JsonObject) = ArchiveRelation(
            a = o.s("a"),
            b = o.s("b"),
            kind = o.s("k"),
            note = o.s("n"),
            since = o.i("s"),
            until = o.i("u"),
            active = o.bo("ac"),
            stage = o.i("stg"),
        )
    }
}

// ---------------------------------------------------------------------------
// 块级增量 delta（AI 抽取结果，存 ai_artifacts，taskType = archive_delta）
// ---------------------------------------------------------------------------

data class ArchiveDelta(
    val from: Int = 0,
    val to: Int = 0,
    val events: List<ArchiveEvent> = emptyList(),
    val changes: List<DeltaChange> = emptyList(),
    val rels: List<DeltaRel> = emptyList(),
    val intros: List<DeltaIntro> = emptyList(),
    val arcEnd: Boolean = false,
    val arcName: String = "",
    /** 该块正文过短（疑似预览残章）被跳过，未调用 AI */
    val skipped: Boolean = false,
) {
    fun toJson(): String = JsonObject().apply {
        addProperty("from", from)
        addProperty("to", to)
        add("ev", JsonArray().apply { events.forEach { add(it.toJson()) } })
        add("chg", JsonArray().apply { changes.forEach { add(it.toJson()) } })
        add("rel", JsonArray().apply { rels.forEach { add(it.toJson()) } })
        add("new", JsonArray().apply { intros.forEach { add(it.toJson()) } })
        addProperty("arcEnd", arcEnd)
        if (arcName.isNotBlank()) addProperty("arcName", arcName)
        if (skipped) addProperty("sk", true)
    }.toString()

    companion object {
        fun fromJson(text: String): ArchiveDelta? {
            val root = runCatching { JsonParser.parseString(text.trim()) }.getOrNull()
                ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            return ArchiveDelta(
                from = root.i("from"),
                to = root.i("to"),
                events = root.arr("ev").mapNotNull { el -> el.takeIf { it.isJsonObject }?.asJsonObject?.let { ArchiveEvent.fromJson(it) } },
                changes = root.arr("chg").mapNotNull { el -> el.takeIf { it.isJsonObject }?.asJsonObject?.let { DeltaChange.fromJson(it) } },
                rels = root.arr("rel").mapNotNull { el -> el.takeIf { it.isJsonObject }?.asJsonObject?.let { DeltaRel.fromJson(it) } },
                intros = root.arr("new").mapNotNull { el -> el.takeIf { it.isJsonObject }?.asJsonObject?.let { DeltaIntro.fromJson(it) } },
                arcEnd = root.bo("arcEnd"),
                arcName = root.s("arcName"),
                skipped = root.bo("sk"),
            )
        }
    }
}

data class DeltaChange(
    val who: String = "",
    val identity: String = "",
    val realm: String = "",
    val realmChapter: Int = 0,
    val techs: List<TechState> = emptyList(),
    val items: List<ItemState> = emptyList(),
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("n", who)
        if (identity.isNotBlank()) addProperty("id", identity)
        if (realm.isNotBlank()) addProperty("realm", realm)
        if (realmChapter > 0) addProperty("rc", realmChapter)
        add("tech", JsonArray().apply { techs.forEach { add(it.toJson()) } })
        add("items", JsonArray().apply { items.forEach { add(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JsonObject) = DeltaChange(
            who = o.s("n"),
            identity = o.s("id"),
            realm = o.s("realm"),
            realmChapter = o.i("rc"),
            techs = o.arr("tech").mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.let { TechState.fromJson(it) } },
            items = o.arr("items").mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.let { ItemState.fromJson(it) } },
        )
    }
}

data class DeltaRel(
    val a: String = "",
    val b: String = "",
    val kind: String = "",
    val change: String = "新",
    val chapter: Int = 0,
    val note: String = "",
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("a", a)
        addProperty("b", b)
        addProperty("k", kind)
        addProperty("s", change)
        addProperty("c", chapter)
        if (note.isNotBlank()) addProperty("note", note)
    }

    companion object {
        fun fromJson(o: JsonObject) = DeltaRel(
            a = o.s("a"),
            b = o.s("b"),
            kind = o.s("k"),
            change = o.s("s").ifBlank { "新" },
            chapter = o.i("c"),
            note = o.s("note"),
        )
    }
}

data class DeltaIntro(
    val name: String = "",
    val semantic: String = "",
    val temperament: String = "",
    val identity: String = "",
    val imp: Int = 1,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("n", name)
        if (semantic.isNotBlank()) addProperty("sem", semantic)
        if (temperament.isNotBlank()) addProperty("tem", temperament)
        if (identity.isNotBlank()) addProperty("id", identity)
        addProperty("imp", imp)
    }

    companion object {
        fun fromJson(o: JsonObject) = DeltaIntro(
            name = o.s("n"),
            semantic = o.s("sem"),
            temperament = o.s("tem"),
            identity = o.s("id"),
            imp = o.i("imp").let { if (it <= 0) 1 else it },
        )
    }
}

// ---------------------------------------------------------------------------
// JSON helpers（本文件内私有）
// ---------------------------------------------------------------------------

private fun JsonObject.s(key: String): String {
    val el = get(key) ?: return ""
    if (el.isJsonNull) return ""
    return runCatching { el.asString }.getOrDefault("").trim()
}

private fun JsonObject.i(key: String): Int {
    val el = get(key) ?: return 0
    if (el.isJsonNull) return 0
    return runCatching { el.asInt }.getOrDefault(0)
}

private fun JsonObject.bo(key: String): Boolean {
    val el = get(key) ?: return false
    if (el.isJsonNull) return false
    return runCatching {
        if (el.isJsonPrimitive && el.asJsonPrimitive.isString) el.asString == "true" else el.asBoolean
    }.getOrDefault(false)
}

private fun JsonObject.arr(key: String): List<com.google.gson.JsonElement> {
    val el = get(key) ?: return emptyList()
    if (!el.isJsonArray) return emptyList()
    return runCatching { el.asJsonArray.toList() }.getOrDefault(emptyList())
}

private fun JsonObject.strArr(key: String): List<String> {
    val el = get(key) ?: return emptyList()
    if (el.isJsonArray) {
        return runCatching {
            el.asJsonArray.mapNotNull { item ->
                item.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asString }.getOrNull() }?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
        }.getOrDefault(emptyList())
    }
    if (el.isJsonPrimitive) {
        val single = runCatching { el.asString }.getOrDefault("").trim()
        return if (single.isBlank()) emptyList() else single.split("、", ",", "，").map { it.trim() }.filter { it.isNotEmpty() }
    }
    return emptyList()
}
