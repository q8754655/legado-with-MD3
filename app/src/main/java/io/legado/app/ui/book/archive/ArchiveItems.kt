package io.legado.app.ui.book.archive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.domain.model.ArchiveCharacter
import io.legado.app.domain.model.ArchivePalette
import io.legado.app.domain.model.BookArchive
import io.legado.app.domain.model.ItemState

/** 同名物品的一条版本记录（谁在哪个章节以什么方式持有、当时的品阶/介绍）。 */
internal data class ItemVersion(
    val holder: String,
    val chapter: Int,
    val act: String,
    val grade: String,
    val detail: String,
)

/** 全书物品总览里的一条（同名物品跨阶段/跨持有者合并）。 */
internal data class ArchiveItemEntry(
    val item: ItemState,
    val holders: List<String>,
    val lost: Boolean,
    val owner: ArchiveCharacter?,
    /** 跨阶段/跨持有者的变动历史（同名物品版本合并后保留沿革） */
    val history: List<ItemVersion> = emptyList(),
)

/** 汇总全书物品：扫描每个有阶段状态的人物（累计库存 bag + 变动 items），同名合并取更高品阶 / 更长介绍 / 最早获得章。 */
internal fun collectArchiveItems(archive: BookArchive): List<ArchiveItemEntry> {
    class Acc(var item: ItemState, val holders: LinkedHashSet<String> = LinkedHashSet()) {
        val history = LinkedHashMap<String, ItemVersion>()
    }
    val map = LinkedHashMap<String, Acc>()
    fun record(acc: Acc, c: ArchiveCharacter, raw: ItemState) {
        val act = raw.act.ifBlank { "得" }
        val v = ItemVersion(
            holder = c.name,
            chapter = raw.chapter.coerceAtLeast(0),
            act = act,
            grade = raw.grade,
            detail = raw.detail,
        )
        val key = "${v.holder}|${v.chapter}|${v.act}|${v.grade}|${v.detail}"
        if (acc.history.containsKey(key)) return
        // 同一条目后续阶段重复出现且没变化时只保留最新一条（最新状态覆盖旧状态）
        val prev = acc.history.values.lastOrNull { it.holder == v.holder }
        if (prev != null && prev.grade == v.grade && prev.detail == v.detail && prev.act == v.act) return
        acc.history[key] = v
    }
    fun put(c: ArchiveCharacter, raw: ItemState) {
        val n = raw.name.trim()
        if (n.isEmpty()) return
        val cur = map[n]
        if (cur == null) {
            val acc = Acc(raw.copy(name = n), LinkedHashSet<String>().apply { add(c.name) })
            record(acc, c, raw)
            map[n] = acc
            return
        }
        cur.holders.add(c.name)
        record(cur, c, raw)
        val old = cur.item
        cur.item = old.copy(
            kind = old.kind.ifBlank { raw.kind },
            grade = if (ArchivePalette.gradeTier(raw.grade) > ArchivePalette.gradeTier(old.grade)) raw.grade else old.grade,
            detail = if (raw.detail.length > old.detail.length) raw.detail else old.detail,
            note = old.note.ifBlank { raw.note },
            chapter = when {
                old.chapter <= 0 -> raw.chapter
                raw.chapter <= 0 -> old.chapter
                else -> minOf(old.chapter, raw.chapter)
            },
        )
    }

    val finalHeld = HashSet<String>()
    archive.characters.forEach { c ->
        c.states.forEach { st ->
            if (st.bag.isNotEmpty()) {
                st.bag.forEach { put(c, it) }
            } else if (st.items.isNotEmpty()) {
                st.items.filter { it.act == "得" || it.act.isBlank() }.forEach { put(c, it) }
            }
        }
        c.states.lastOrNull()?.bag?.forEach { finalHeld.add(it.name.trim()) }
    }
    return map.values.map { acc ->
        val heroName = archive.theme.protagonist
        val holders = acc.holders.toList().sortedBy { if (it == heroName) 0 else 1 }
        ArchiveItemEntry(
            item = acc.item.copy(act = "得"),
            holders = holders,
            lost = acc.item.name.trim() !in finalHeld,
            owner = archive.characters.firstOrNull { it.name == holders.firstOrNull() } ?: archive.protagonist,
            history = acc.history.values.sortedWith(
                compareBy<ItemVersion> { if (it.chapter <= 0) Int.MAX_VALUE else it.chapter }
                    .thenBy { if (it.holder == archive.theme.protagonist) 0 else 1 }
                    .thenBy { it.holder }
            ),
        )
    }.sortedWith(
        compareByDescending<ArchiveItemEntry> { ArchivePalette.gradeTier(it.item.grade) }
            .thenBy { it.item.chapter }
            .thenBy { it.item.name }
    )
}

/** 全书物品总览（物品柜）：品阶筛选 + 搜索，点条目打开 T2 物品弹窗。 */
@Composable
internal fun ArchiveItemsOverlay(
    archive: BookArchive,
    tone: ArchiveTone,
    art: ArchiveArtState,
    onPick: (ItemState, ArchiveCharacter?, List<ItemVersion>) -> Unit,
    onClose: () -> Unit,
) {
    val all = remember(archive) { collectArchiveItems(archive) }
    var query by rememberSaveable { mutableStateOf("") }
    var gradeFilter by rememberSaveable { mutableStateOf(-1) }
    val shown = remember(all, query, gradeFilter) {
        val q = query.trim()
        all.filter { e ->
            (gradeFilter < 0 || ArchivePalette.gradeTier(e.item.grade) == gradeFilter) &&
                (q.isEmpty() || e.item.name.contains(q, true) || e.item.kind.contains(q, true) ||
                    e.item.detail.contains(q, true) || e.holders.any { it.contains(q, true) })
        }
    }
    val accent = tone.strong
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB30A0812))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClose() },
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .clip(shape)
                .background(Brush.verticalGradient(listOf(Color(0xF2272238), Color(0xF2120F1A))))
                .border(1.dp, accent.copy(alpha = 0.38f), shape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .padding(horizontal = 16.dp)
                .padding(top = 14.dp, bottom = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("全书物品", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Black)
                    Text(
                        "共 ${all.size} 件 · 按品阶排序 · 点条目看详情",
                        color = Color.White.copy(alpha = 0.62f),
                        fontSize = 10.5.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f))
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✕", color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                cursorBrush = SolidColor(tone.accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                "搜索物品名 / 类型 / 介绍 / 持有者…",
                                color = Color.White.copy(alpha = 0.4f),
                                fontSize = 12.5.sp,
                            )
                        }
                        inner()
                    }
                },
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val filters = listOf(-1 to "全部", 4 to "传说", 3 to "史诗", 2 to "精良", 1 to "良品", 0 to "凡品")
                filters.forEach { (tier, label) ->
                    val sel = gradeFilter == tier
                    val light = if (tier >= 0) gradeStyle(ArchivePalette.GRADE_NAMES[tier]).light else Color.White
                    Text(
                        text = label,
                        color = if (sel) Color(0xFF14111C) else light.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(if (sel) light else Color.White.copy(alpha = 0.10f))
                            .clickable { gradeFilter = tier }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            if (shown.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        if (all.isEmpty()) "还没有记录到物品" else "没有符合条件的物品",
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 12.sp,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(shown, key = { it.item.name }) { e ->
                        ItemRow(e, art, onPick)
                    }
                }
            }
        }
    }
}

@Composable
private fun ItemRow(
    e: ArchiveItemEntry,
    art: ArchiveArtState,
    onPick: (ItemState, ArchiveCharacter?, List<ItemVersion>) -> Unit,
) {
    val item = e.item
    val gs = gradeStyleOf(item)
    val key = artKeyOf(item.name)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .clickable { onPick(item, e.owner, e.history) }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ItemVisual(
            glyph = glyphOf(item),
            seal = item.name.take(1),
            grade = gs,
            artUri = art.images[key],
            generating = art.generating[key] == true,
            modifier = Modifier.size(44.dp),
            radius = 10.dp,
            glyphSize = 22.dp,
            sealFont = 17.sp,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.name,
                color = gs.light,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${item.grade.ifBlank { gs.name }} ${gs.stars} · ${item.kind.ifBlank { "物品" }} · 第${item.chapter}章" +
                    (if (e.lost) " · 已失去" else "") +
                    (if (e.history.size > 1) " · 沿革 ${e.history.size} 条" else ""),
                color = Color.White.copy(alpha = 0.62f),
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.detail.isNotBlank()) {
                Text(
                    text = item.detail,
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "持有者 " + e.holders.joinToString("、"),
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text("›", color = Color.White.copy(alpha = 0.45f), fontSize = 16.sp)
    }
}
