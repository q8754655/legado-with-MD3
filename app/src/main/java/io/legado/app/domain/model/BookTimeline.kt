package io.legado.app.domain.model

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 全本总结（整体时间线）数据模型。
 *
 * 事件按「故事世界内真实发生时间」排序（不是章节顺序）；章节号均为 1-based（展示口径「第 N 章」，
 * 跳转时再转成阅读页的 0-based 章节 index）。
 */
data class BookTimeline(
    val span: String = "",
    val eras: List<BookTimelineEra> = emptyList(),
    val events: List<BookTimelineEvent> = emptyList(),
) {
    /** 人物索引：从事件里聚合出现次数，按次数降序（不单独信任模型给的统计）。 */
    val people: List<BookTimelinePerson>
        get() {
            val counter = HashMap<String, Int>()
            events.forEach { ev ->
                ev.people.forEach { raw ->
                    val name = raw.trim()
                    if (name.isNotEmpty()) counter[name] = (counter[name] ?: 0) + 1
                }
            }
            return counter.entries
                .map { BookTimelinePerson(it.key, it.value) }
                .sortedWith(compareByDescending<BookTimelinePerson> { it.count }.thenBy { it.name })
        }

    /** 某个年代段的事件（保持时间线顺序）。 */
    fun eventsOfEra(eraIndex: Int): List<BookTimelineEvent> {
        if (eras.isEmpty()) return events
        return events.filter { it.era.coerceIn(0, eras.lastIndex) == eraIndex }
    }

    /** 某个角色的全部事件（保持时间线顺序）。 */
    fun eventsOfPerson(name: String): List<BookTimelineEvent> =
        events.filter { ev -> ev.people.any { it.trim() == name } }

    fun toJson(): String {
        val root = JsonObject()
        root.addProperty("span", span)
        val eraArr = JsonArray()
        eras.forEach { era ->
            eraArr.add(JsonObject().apply {
                addProperty("name", era.name)
                addProperty("scene", era.scene)
            })
        }
        root.add("eras", eraArr)
        val evArr = JsonArray()
        events.forEach { ev ->
            evArr.add(JsonObject().apply {
                addProperty("t", ev.time)
                addProperty("ti", ev.title)
                add("p", JsonArray().apply { ev.people.forEach { add(it) } })
                addProperty("s", ev.summary)
                addProperty("im", ev.impact)
                addProperty("f", ev.fromChapter)
                addProperty("to", ev.toChapter)
                addProperty("b", ev.backfill)
                if (ev.revealChapter != null) addProperty("rv", ev.revealChapter) else add("rv", com.google.gson.JsonNull.INSTANCE)
                addProperty("era", ev.era)
            })
        }
        root.add("events", evArr)
        return root.toString()
    }

    companion object {
        fun fromJson(text: String): BookTimeline? {
            val root = runCatching { JsonParser.parseString(text.trim()) }.getOrNull()
                ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            val eras = ArrayList<BookTimelineEra>()
            root.get("eras")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
                val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val name = o.str("name").ifBlank { o.str("label") }
                if (name.isNotBlank()) eras.add(BookTimelineEra(name.take(20), o.str("scene").take(30)))
            }
            val events = ArrayList<BookTimelineEvent>()
            root.get("events")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
                val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val title = o.str("ti").ifBlank { o.str("title") }
                if (title.isBlank()) return@forEach
                val people = o.stringArray("p")
                var from = o.int("f").let { if (it <= 0) o.int("from") else it }
                var to = o.int("to").let { if (it <= 0) from else it }
                if (from > to) {
                    val tmp = from; from = to; to = tmp
                }
                val rv = o.int("rv").takeIf { it > 0 }
                events.add(
                    BookTimelineEvent(
                        time = o.str("t").ifBlank { o.str("time") },
                        title = title,
                        people = people,
                        summary = o.str("s").ifBlank { o.str("summary") },
                        impact = o.str("im").ifBlank { o.str("impact") },
                        fromChapter = from.coerceAtLeast(0),
                        toChapter = to.coerceAtLeast(0),
                        backfill = o.bool("b"),
                        revealChapter = rv,
                        era = o.int("era").coerceAtLeast(0),
                    )
                )
            }
            if (events.isEmpty() && eras.isEmpty() && root.str("span").isBlank()) return null
            val finalEras = when {
                eras.isNotEmpty() -> eras
                events.isNotEmpty() -> listOf(BookTimelineEra("全书"))
                else -> emptyList()
            }
            val clamped = if (finalEras.isEmpty()) {
                events.map { it.copy(era = 0) }
            } else {
                events.map { it.copy(era = it.era.coerceIn(0, finalEras.lastIndex)) }
            }
            return BookTimeline(span = root.str("span"), eras = finalEras, events = clamped)
        }

        private fun JsonObject.str(key: String): String {
            val el = get(key) ?: return ""
            if (el.isJsonNull) return ""
            return runCatching { el.asString }.getOrDefault("").trim()
        }

        private fun JsonObject.int(key: String): Int {
            val el = get(key) ?: return 0
            if (el.isJsonNull) return 0
            return runCatching { el.asInt }.getOrDefault(0)
        }

        private fun JsonObject.bool(key: String): Boolean {
            val el = get(key) ?: return false
            if (el.isJsonNull) return false
            return runCatching { el.asBoolean }.getOrDefault(false)
        }

        private fun JsonObject.stringArray(key: String): List<String> =
            get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { el ->
                el.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asString }.getOrNull() }
                    ?.trim()?.takeIf { it.isNotEmpty() }
            } ?: emptyList()
    }
}

data class BookTimelineEra(
    val name: String,
    val scene: String = "",
)

data class BookTimelineEvent(
    val time: String = "",
    val title: String = "",
    val people: List<String> = emptyList(),
    val summary: String = "",
    val impact: String = "",
    /** 来源章节（1-based，含）。 */
    val fromChapter: Int = 0,
    val toChapter: Int = 0,
    /** 是否为「早于正文开篇」的回溯 / 前传 / 回忆事件（按真实发生时间排在时间线上）。 */
    val backfill: Boolean = false,
    /** 回溯事件在正文第几章被揭示（1-based）。 */
    val revealChapter: Int? = null,
    /** 所属年代段下标（对应 [BookTimeline.eras]）。 */
    val era: Int = 0,
)

data class BookTimelinePerson(
    val name: String,
    val count: Int,
)
