package io.legado.app.ui.book.archive

import io.legado.app.domain.model.ArchiveCharacter
import io.legado.app.domain.model.ArchivePalette
import io.legado.app.domain.model.BookArchive
import io.legado.app.domain.model.BookCodex
import io.legado.app.domain.model.CodexPresets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 伴读档案导出（Markdown）：把当前档案的阶段 / 人物 / 关系 / 时间线 / 物品总览整理成一份可读的 .md 文本。
 * 纯文本生成，不依赖 Android 环境，便于单测与复用；文件落盘 / 分享在页面层做。
 */
internal object ArchiveExport {

    fun toMarkdown(archive: BookArchive, bookName: String, author: String = "", codex: BookCodex? = null): String {
        val sb = StringBuilder(8192)
        val title = bookName.ifBlank { "未命名书籍" }
        sb.appendLine("# 《$title》伴读档案")
        sb.appendLine()
        val meta = buildList {
            if (author.isNotBlank()) add("作者：$author")
            val tot = if (archive.totalChapters > 0) " / 全书 ${archive.totalChapters} 章" else ""
            add("分析进度：已分析至第 ${archive.analyzedTo} 章$tot")
            add("题材：${modeLabel(archive.theme.mode)}")
            archive.theme.protagonist.takeIf { it.isNotBlank() }?.let { add("主角：$it") }
            if (archive.shortBlocks.isNotEmpty()) add("跳过残章：${archive.shortBlocks.joinToString("；")}")
            if (codex != null && codex.entries.isNotEmpty()) add("${codex.mainShelfName}词条：${codex.entries.size} 条")
        }
        sb.appendLine("> " + meta.joinToString(" ｜ "))
        sb.appendLine(">")
        sb.appendLine("> 由阅读MD3 伴读档案导出 · ${today()}")
        sb.appendLine()

        // ---------- 阶段 ----------
        sb.appendLine("## 一、阶段")
        if (archive.stages.isEmpty()) {
            sb.appendLine("_暂无阶段数据_")
            sb.appendLine()
        } else {
            archive.stages.forEachIndexed { idx, stage ->
                sb.appendLine()
                sb.appendLine("### ${idx + 1}. ${stage.name.ifBlank { "第${stage.from}–${stage.to}章" }}（第 ${stage.from}–${stage.to} 章）")
                val evs = archive.eventsOfStage(stage.index)
                if (evs.isNotEmpty()) {
                    sb.appendLine()
                    sb.appendLine("**阶段事件**")
                    evs.forEach { ev ->
                        sb.append("- ").append(eventLine(ev)).appendLine()
                    }
                }
                archive.characters.forEach { c ->
                    val st = c.states.lastOrNull { it.stage == stage.index } ?: return@forEach
                    val parts = buildList {
                        st.identity.takeIf { it.isNotBlank() }?.let { add("身份：$it") }
                        st.realm.takeIf { it.isNotBlank() }?.let { r ->
                            add("境界：$r" + if (st.realmChapter > 0) "（第${st.realmChapter}章）" else "")
                        }
                        if (st.techs.isNotEmpty()) {
                            add("功法：" + st.techs.joinToString("、") { t ->
                                t.name + if (t.level.isNotBlank()) "（${t.level}）" else ""
                            })
                        }
                        val items = if (st.bag.isNotEmpty()) st.bag else st.items
                        if (items.isNotEmpty()) {
                            add("物品：" + items.joinToString("、") { it.name + if (it.grade.isNotBlank()) "(${it.grade})" else "" })
                        }
                    }
                    if (parts.isEmpty()) return@forEach
                    val isHero = c.name == archive.theme.protagonist || (archive.theme.protagonist.isBlank() && c.tier >= 2)
                    sb.append("- **${c.name}**${if (isHero) "（主角）" else ""} · ").append(parts.joinToString(" ｜ ")).appendLine()
                }
            }
            sb.appendLine()
        }

        // ---------- 人物 ----------
        sb.appendLine("## 二、人物")
        if (archive.characters.isEmpty()) {
            sb.appendLine("_暂无人物数据_")
            sb.appendLine()
        } else {
            archive.characters.sortedWith(
                compareBy<ArchiveCharacter> { -it.tier }.thenBy { -it.imp }.thenBy { it.firstChapter }
            ).forEach { c ->
                sb.appendLine()
                sb.appendLine("### ${c.name}${if (c.role.isNotBlank()) " · ${c.role}" else ""}")
                val info = buildList {
                    add("定位：${tierLabel(c.tier)}")
                    if (c.firstChapter > 0) add("首次登场：第${c.firstChapter}章")
                    add("事件 ${archive.eventsOf(c.name).size} 条")
                }
                sb.appendLine("- " + info.joinToString(" ｜ "))
                if (c.oneLine.isNotBlank()) sb.appendLine("- 一句话：${c.oneLine}")
                if (c.temperament.isNotBlank()) sb.appendLine("- 性格：${c.temperament}")
                val last = c.states.lastOrNull()
                if (last != null) {
                    val cur = buildList {
                        last.identity.takeIf { it.isNotBlank() }?.let { add("身份：$it") }
                        last.realm.takeIf { it.isNotBlank() }?.let { add("境界：$it") }
                        if (last.techs.isNotEmpty()) {
                            add("功法：" + last.techs.joinToString("、") { t ->
                                t.name + if (t.level.isNotBlank()) "（${t.level}）" else ""
                            })
                        }
                        val items = if (last.bag.isNotEmpty()) last.bag else last.items
                        if (items.isNotEmpty()) add("物品：" + items.joinToString("、") { it.name })
                    }
                    if (cur.isNotEmpty()) sb.appendLine("- 截至第${last.stage + 1}阶段：${cur.joinToString(" ｜ ")}")
                }
            }
            sb.appendLine()
        }

        // ---------- 关系 ----------
        sb.appendLine("## 三、关系")
        if (archive.relations.isEmpty()) {
            sb.appendLine("_暂无关系数据_")
            sb.appendLine()
        } else {
            archive.relations.forEach { r ->
                sb.append("- **${r.a} ⇄ ${r.b}**：${r.kind.ifBlank { "关系" }}")
                if (r.since > 0) sb.append("（始于第${r.since}章")
                else sb.append("（")
                sb.append(if (r.active) "，当前仍成立）" else if (r.until > 0) "，终于第${r.until}章）" else "，已断）")
                if (r.note.isNotBlank()) sb.append(" ").append(r.note)
                sb.appendLine()
            }
            sb.appendLine()
        }

        // ---------- 时间线 ----------
        sb.appendLine("## 四、事件时间线")
        if (archive.events.isEmpty()) {
            sb.appendLine("_暂无事件数据_")
            sb.appendLine()
        } else {
            archive.events.sortedBy { it.chapter }.forEach { ev ->
                sb.append("- ").append(eventLine(ev)).appendLine()
            }
            sb.appendLine()
        }

        // ---------- 物品总览 ----------
        sb.appendLine("## 五、全书物品")
        val items = collectArchiveItems(archive)
        if (items.isEmpty()) {
            sb.appendLine("_暂无物品数据_")
            sb.appendLine()
        } else {
            items.forEach { e ->
                val it = e.item
                sb.append("- **${it.name}**")
                val tags = buildList {
                    add(it.grade.ifBlank { ArchivePalette.GRADE_NAMES[ArchivePalette.gradeTier(it.grade)] })
                    add(it.kind.ifBlank { "物品" })
                    if (it.chapter > 0) add("首见第${it.chapter}章")
                    add("持有者：" + e.holders.joinToString("、"))
                    if (e.lost) add("已失去")
                }
                sb.append("（").append(tags.joinToString(" · ")).append("）")
                sb.appendLine()
                if (it.detail.isNotBlank()) sb.append("  - 介绍：${it.detail}\n")
                if (it.note.isNotBlank()) sb.append("  - 备注：${it.note}\n")
                if (e.history.size > 1) {
                    sb.append("  - 沿革：").append(
                        e.history.joinToString("；") { v ->
                            buildString {
                                append(if (v.chapter > 0) "第${v.chapter}章" else "章节未记")
                                append(" ")
                                append(v.holder.ifBlank { "未知" })
                                append(" ")
                                append(v.act)
                                if (v.grade.isNotBlank()) append("(${v.grade})")
                                if (v.detail.isNotBlank()) append("「${v.detail.take(24)}${if (v.detail.length > 24) "…" else ""}」")
                            }
                        }
                    ).appendLine()
                }
            }
            sb.appendLine()
        }

        // ---------- 设定集（藏经阁 / 异能阁 / 法师塔 / 灰雾之上 / 灵兽谱 / 轮回手册 …） ----------
        if (codex != null && codex.entries.isNotEmpty()) {
            val shelfTitle = codex.mainShelfName.ifBlank { "藏经阁" }
            sb.appendLine("## 六、$shelfTitle")
            val sys = codex.system
            val sysLine = buildList {
                add("题材：${CodexPresets.typeLabel(sys.type)}")
                if (sys.name.isNotBlank()) add("体系：${sys.name}")
                val ladder = sys.ladder.ifBlank { CodexPresets.defaultLadder(sys.type) }
                add("阶梯：$ladder")
                add("整理至第 ${codex.analyzedTo} 章")
            }.joinToString(" ｜ ")
            sb.appendLine()
            sb.appendLine("> $sysLine")
            if (sys.note.isNotBlank()) sb.appendLine("> ${sys.note}")
            sb.appendLine()
            val byShelf = codex.entries.groupBy { it.shelf }
            codex.shelves.forEach { shelf ->
                val list = byShelf[shelf.id].orEmpty()
                if (list.isEmpty()) return@forEach
                sb.appendLine()
                sb.appendLine("### ${shelf.name}（${list.size}）")
                list.forEach { e ->
                    val head = buildString {
                        append("- **").append(e.name).append("**")
                        val tags = buildList {
                            if (e.category.isNotBlank()) add(e.category)
                            e.aliases.takeIf { it.isNotEmpty() }?.let { add("又名 " + it.joinToString("、")) }
                            if (e.group.isNotBlank()) add("所属 ${e.group}")
                            if (e.firstChapter > 0) add("首见第${e.firstChapter}章")
                        }
                        if (tags.isNotEmpty()) append("（").append(tags.joinToString(" · ")).append("）")
                    }
                    sb.appendLine(head)
                    if (e.summary.isNotBlank()) sb.append("  - 简介：${e.summary}\n")
                    if (e.abilities.isNotEmpty()) {
                        sb.append("  - 能力：").append(
                            e.abilities.joinToString("；") { ab ->
                                buildString {
                                    append(ab.name)
                                    if (ab.effect.isNotBlank()) append("：").append(ab.effect)
                                    if (ab.cost.isNotBlank()) append("（代价/限制：").append(ab.cost).append("）")
                                }
                            }
                        ).appendLine()
                    }
                    if (e.tiers.isNotEmpty()) {
                        sb.append("  - 阶梯：").append(
                            e.tiers.joinToString(" → ") { t ->
                                t.level + if (t.name.isNotBlank()) "·${t.name}" else ""
                            }
                        ).appendLine()
                    }
                    if (e.ceiling.isNotBlank()) sb.append("  - 修炼上限：${e.ceiling}\n")
                    if (e.requirement.isNotBlank()) sb.append("  - 条件/代价：${e.requirement}\n")
                    if (e.extras.isNotEmpty()) {
                        sb.append("  - 补充：").append(e.extras.joinToString("；") { "${it.label}：${it.value}" }).appendLine()
                    }
                    if (e.relations.isNotEmpty()) {
                        sb.append("  - 关系：").append(
                            e.relations.joinToString("；") { r ->
                                r.type + " → " + r.target + if (r.note.isNotBlank()) "（${r.note}）" else ""
                            }
                        ).appendLine()
                    }
                    if (e.people.isNotEmpty()) {
                        sb.append("  - 修习/持有：").append(
                            e.people.joinToString("、") { p ->
                                buildString {
                                    append(p.who)
                                    val extra = buildList {
                                        if (p.role.isNotBlank()) add(p.role)
                                        if (p.level.isNotBlank()) add(p.level)
                                        if (p.chapter > 0) add("第${p.chapter}章")
                                    }
                                    if (extra.isNotEmpty()) append("（").append(extra.joinToString("·")).append("）")
                                }
                            }
                        ).appendLine()
                    }
                }
            }
            sb.appendLine()
        }

        return sb.toString().trimEnd() + "\n"
    }

    private fun eventLine(ev: io.legado.app.domain.model.ArchiveEvent): String = buildString {
        append("第${ev.chapter}章")
        if (ev.type.isNotBlank()) append(" [${ev.type}]")
        if (ev.people.isNotEmpty()) append(" ").append(ev.people.joinToString("、"))
        append("：").append(ev.text)
        if (ev.backfill && ev.reveal > 0) append("（回溯，第${ev.reveal}章揭示）")
    }

    private fun modeLabel(mode: String): String = when (mode) {
        "combat" -> "战斗/修炼（装备栏）"
        "mystery" -> "悬疑/规则（线索面板）"
        else -> "都市/日常（随身面板）"
    }

    private fun tierLabel(tier: Int): String = when (tier) {
        2 -> "核心"
        1 -> "重点"
        else -> "配角"
    }

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date())
}

/** 导出文件名里不安全字符的清理。 */
internal fun safeExportFileName(raw: String): String {
    val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_").trim().trim('.')
    return cleaned.take(48).ifBlank { "伴读档案" }
}
