package io.legado.app.domain.usecase

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.data.entities.AiArtifact
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.repository.BookRepository
import io.legado.app.domain.gateway.AiArtifactGateway
import io.legado.app.domain.gateway.AiProfileGateway
import io.legado.app.domain.gateway.AiTextGateway
import io.legado.app.domain.model.AiGenerateRequest
import io.legado.app.domain.model.AiMessage
import io.legado.app.domain.model.AiMessageRole
import io.legado.app.domain.model.AiTaskPresetConfig
import io.legado.app.domain.model.AiTaskType
import io.legado.app.domain.model.BookArchive
import io.legado.app.domain.model.BookCodex
import io.legado.app.domain.model.CodexAbility
import io.legado.app.domain.model.CodexEntry
import io.legado.app.domain.model.CodexExtra
import io.legado.app.domain.model.CodexPerson
import io.legado.app.domain.model.CodexPresets
import io.legado.app.domain.model.CodexRelation
import io.legado.app.domain.model.CodexShelf
import io.legado.app.domain.model.CodexSystem
import io.legado.app.domain.model.CodexTemplate
import io.legado.app.domain.model.CodexTemplates
import io.legado.app.domain.model.CodexTier
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.utils.MD5Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * 书级设定集（藏经阁 / 异能阁 / 法师塔 / 灰雾之上 / 灵兽谱 / 轮回手册 …）生成用例。
 *
 * 流水线（方案 B）：
 *  1. 本地书按每 10 章切块 → 每块抽「体系类型/sys + 本块提到的全部设定词条 lib」→ 存 codex_delta（断点续跑）
 *  2. 代码层归并：同名/别名合并能力、阶梯、上限、条件、关系、人物；把人物档案里已记录的功法（TechState）回填成词条人物
 *  3. 批量补全（codex_enrich，10 条/次，按词条内容哈希缓存）：补全能力/阶梯/上限/条件/关系/分组/题材字段
 *  4. 终稿 codex_final 存 ai_artifacts（复用档案同一套存储，不动数据库）
 *
 * 题材自适应：修仙=藏经阁·功法；异能=异能阁·异能；魔法=法师塔·法术；诡秘=灰雾之上·途径（序列/相邻可互换）；
 * 御兽/宝可梦=灵兽谱（属性/技能/进化）；无限流=轮回手册（世界志/规则录/强化谱/怪物志 多书架）。
 */
class GenerateBookCodexUseCase(
    private val aiProfileGateway: AiProfileGateway,
    private val aiTextGateway: AiTextGateway,
    private val aiArtifactGateway: AiArtifactGateway,
    private val bookRepository: BookRepository,
) {

    data class Progress(
        val stage: String,
        val done: Int = 0,
        val total: Int = 0,
    )

    private val generateMutex = Mutex()

    /** 读取已缓存设定集；没有或解析失败返回 null。 */
    suspend fun loadCached(bookUrl: String): BookCodex? {
        val arts = runCatching {
            aiArtifactGateway.observeBookArtifacts(bookUrl, TASK_FINAL).first()
        }.getOrNull().orEmpty()
            .filter { it.status == AiArtifact.STATUS_SUCCESS && !it.output.isNullOrBlank() }
        val latest = arts.maxByOrNull { it.updatedAt }
        if (latest != null && latest.promptHash == AGG_VERSION) {
            runCatching { BookCodex.fromJson(latest.output.orEmpty()) }.getOrNull()?.let { return it }
        }
        val rebuilt = runCatching { reaggregate(bookUrl) }.getOrNull()
        if (rebuilt != null) return rebuilt
        // 旧版本 final（AGG_VERSION 不符）且无法离线重聚合时返回 null，交给上层重新整理，避免继续展示旧缓存
        return if (latest?.promptHash == AGG_VERSION) {
            latest.let { runCatching { BookCodex.fromJson(it.output.orEmpty()) }.getOrNull() }
        } else null
    }

    /** 仅用已缓存的块 delta + 补全缓存离线重聚合（不调 AI）。 */
    private suspend fun reaggregate(bookUrl: String): BookCodex? = withContext(Dispatchers.IO) {
        val book = bookRepository.getBook(bookUrl) ?: return@withContext null
        if (!book.isLocal) return@withContext null
        val chapters = bookRepository.getChapters(bookUrl).filter { !it.isVolume }.sortedBy { it.index }
        if (chapters.isEmpty()) return@withContext null
        val cached = loadDeltaCache(bookUrl)
        if (cached.isEmpty()) return@withContext null
        val deltas = cached.values.map { it.second }.sortedBy { it.from }
        val archive = loadArchive(bookUrl)
        val tpl = loadCachedTemplate(bookUrl) ?: keywordTemplate(book)
            ?: CodexTemplates.byFamily(
                deltas.mapNotNull { it.sys?.type }.filter { it != "other" }
                    .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: "other"
            )
        val merged = buildMerged(deltas, archive, book, tpl)
        val withCache = applyEnrichCache(bookUrl, merged.entries)
        val codex = finalize(merged, withCache, chapters.size, deltas.maxOf { it.to }.coerceAtMost(chapters.size), tpl)
        persistFinal(bookUrl, "reaggregate", codex)
        Log.i(TAG, "reaggregate entries=${codex.entries.size} shelves=${codex.shelves.joinToString("/") { it.name }} type=${codex.system.type} tpl=${codex.system.template}")
        codex
    }

    /**
     * 生成 / 增量更新设定集。
     * @param upTo 分析到第几章（含）；只会处理整块已覆盖的块，不足一块时至少处理第一块。
     * @param force true = 忽略块缓存重新抽取。
     */
    suspend fun generate(
        book: Book,
        upTo: Int = Int.MAX_VALUE,
        force: Boolean = false,
        onProgress: (Progress) -> Unit = {},
    ): BookCodex = generateMutex.withLock {
        withContext(Dispatchers.IO) {
            generateLocked(book, upTo, force, onProgress)
        }
    }

    private suspend fun generateLocked(
        book: Book,
        upTo: Int,
        force: Boolean,
        onProgress: (Progress) -> Unit,
    ): BookCodex {
        if (!book.isLocal) error("设定集仅支持本地 EPUB / TXT 书籍")
        val preset = resolvePreset()
            ?: error("还没有配置 AI 模型，请先在「AI 设置」中添加文本模型并设为默认")
        val allChapters = bookRepository.getChapters(book.bookUrl).sortedBy { it.index }
        val chapters = allChapters.filter { !it.isVolume }
        if (chapters.isEmpty()) error("这本书还没有解析出章节，请先打开一次书籍刷新目录后再试")
        val totalCh = chapters.size
        val blocks = buildBlocks(chapters)
        val targets: List<CodexBlock> = if (upTo >= Int.MAX_VALUE) blocks
        else blocks.filter { it.to <= upTo }.ifEmpty { listOf(blocks.first()) }

        val cached = loadDeltaCache(book.bookUrl)
        val deltas = ConcurrentHashMap<Int, CodexDelta>()
        blocks.forEach { b -> cached[b.order]?.let { deltas[b.order] = it.second } }

        onProgress(Progress("正在读取章节正文…", 0, targets.size))
        var readCount = 0
        targets.forEach { b ->
            readBlockText(book, b)
            readCount++
            if (readCount % 2 == 0 || readCount == targets.size) {
                onProgress(Progress("正在读取章节正文…", readCount, targets.size))
            }
        }

        val readable = targets.filter { it.text.isNotBlank() }
        if (readable.isEmpty()) {
            error("读取不到《${book.name}》的正文：书籍文件的访问权限可能已失效，请先打开这本书，按提示重新授权书籍所在文件夹后再试")
        }
        val shortBlocks = readable.filter { b ->
            b.text.length < MIN_BLOCK_CHARS || b.realChapters * 2 < b.chapters.size
        }
        val shortOrders = shortBlocks.map { it.order }.toSet()
        shortBlocks.forEach { b ->
            val d = CodexDelta(from = b.from, to = b.to, skipped = true)
            deltas[b.order] = d
            runCatching { persistDelta(book.bookUrl, b, preset.model.id, d) }
            Log.i(TAG, "block#${b.order} ${b.from}-${b.to} SKIP 正文过短，不调 AI")
        }
        val todo = readable.filter { b ->
            b.order !in shortOrders && (force || cached[b.order]?.first != b.hashKey())
        }
        Log.i(TAG, "blocks=${blocks.size} targets=${targets.size} cached=${cached.size} todo=${todo.size} short=${shortBlocks.size} force=$force")

        val sem = Semaphore(2)
        val lastError = AtomicReference<String?>(null)
        val doneCount = java.util.concurrent.atomic.AtomicInteger(readable.size - todo.size)
        val failedRanges = java.util.concurrent.CopyOnWriteArrayList<String>()
        val known = knownHints(cached.values.map { it.second })
        val template = chooseTemplate(preset, book, readable.firstOrNull()?.text?.take(1500).orEmpty(), lastError)
        known.shelves = template.shelves.map { "${it.id}=${it.name}" }

        coroutineScope {
            todo.map { b ->
                async {
                    sem.withPermit {
                        onProgress(Progress("正在整理设定词条…（${doneCount.get()}/${readable.size}）", doneCount.get(), readable.size))
                        val delta = extractBlock(preset, book, b, known, template, lastError)
                        if (delta != null) {
                            deltas[b.order] = delta
                            persistDelta(book.bookUrl, b, preset.model.id, delta)
                            val done = doneCount.incrementAndGet()
                            Log.i(TAG, "block#${b.order} ${b.from}-${b.to} ok lib=${delta.entries.size} sys=${delta.sys?.type ?: ""}")
                            onProgress(Progress("正在整理设定词条…（$done/${readable.size}）", done, readable.size))
                        } else {
                            failedRanges.add("第 ${b.from}–${b.to} 章")
                            Log.w(TAG, "block#${b.order} ${b.from}-${b.to} FAILED: ${lastError.get()}")
                        }
                    }
                }
            }.forEach { it.await() }
        }

        val ordered = blocks.mapNotNull { deltas[it.order] }.sortedBy { it.from }
        if (ordered.isEmpty()) {
            error("AI 分析失败：${lastError.get()?.takeIf { it.isNotBlank() } ?: "没有返回可用内容"}，请稍后重试")
        }
        val archive = loadArchive(book.bookUrl)
        val merged = buildMerged(ordered, archive, book, template)
        // 先预排一次，拿到书架归属用于补全提示与缓存键
        val draft = finalize(merged, merged.entries, totalCh, ordered.maxOf { it.to }.coerceAtMost(totalCh), template)

        // 补全：先吃补全缓存，未命中且内容变化的词条批量调 AI
        val cache = loadEnrichCache(book.bookUrl)
        val pending = ArrayList<Pair<Int, CodexEntry>>()
        val updated = draft.entries.toMutableList()
        draft.entries.forEachIndexed { i, e ->
            val hit = cache[enrichKey(e)]
            if (hit != null && hit.first == entryHash(e)) {
                val enr = runCatching { CodexEntry.fromJson(JsonParser.parseString(hit.second).asJsonObject) }.getOrNull()
                if (enr != null) {
                    updated[i] = mergeEnriched(e, enr)
                    return@forEachIndexed
                }
            }
            pending.add(i to e)
        }
        var cursor = 0
        var calls = 0
        val allNames = draft.entries.map { it.name }
        while (cursor < pending.size && calls < MAX_ENRICH_BATCHES) {
            val batch = pending.subList(cursor, minOf(cursor + ENRICH_BATCH, pending.size)).toList()
            cursor += batch.size
            calls++
            onProgress(Progress("正在补全设定…（${cursor.coerceAtMost(pending.size)}/${pending.size}）", cursor, pending.size))
            val enriched = enrichBatch(preset, book, draft.system, allNames, batch.map { it.second }, template, lastError)
            if (enriched == null) {
                Log.w(TAG, "enrich batch failed (${batch.size})")
                continue
            }
            batch.forEach { (idx, base) ->
                val hit = enriched[normKey(base.name)] ?: return@forEach
                val mergedEntry = mergeEnriched(base, hit)
                updated[idx] = mergedEntry
                runCatching { persistEnrichCache(book.bookUrl, preset.model.id, base, hit) }
            }
        }
        if (pending.isNotEmpty()) {
            Log.i(TAG, "enrich pending=${pending.size} batches=$calls hits=${draft.entries.size - pending.size}")
        }
        val codex = finalize(merged, updated, totalCh, ordered.maxOf { it.to }.coerceAtMost(totalCh), template)
        persistFinal(book.bookUrl, preset.model.id, codex)
        Log.i(TAG, "codex entries=${codex.entries.size} shelves=${codex.shelves.joinToString("/") { it.name }} type=${codex.system.type} analyzedTo=${codex.analyzedTo}/$totalCh")
        if (failedRanges.isNotEmpty()) {
            error("${failedRanges.joinToString("、")}整理失败（${lastError.get()?.takeIf { it.isNotBlank() } ?: "AI 未返回可用内容"}）。已完成的部分已缓存，重试只会补失败的部分。")
        }
        return codex
    }

    // ---------------------------------------------------------------------
    // 块读取
    // ---------------------------------------------------------------------

    private data class CodexBlock(
        val order: Int,
        val from: Int,
        val to: Int,
        val chapters: List<BookChapter>,
        var text: String = "",
        var realChapters: Int = 0,
    ) {
        fun hashKey(): String = MD5Utils.md5Encode("codex|$from-$to\n$text")
    }

    private fun buildBlocks(chapters: List<BookChapter>): List<CodexBlock> =
        chapters.chunked(BLOCK_CHAPTERS).mapIndexed { i, group ->
            CodexBlock(
                order = i,
                from = group.first().index + 1,
                to = group.last().index + 1,
                chapters = group,
            )
        }

    private suspend fun readBlockText(book: Book, block: CodexBlock) {
        if (block.text.isNotEmpty()) return
        var real = 0
        block.text = buildString {
            block.chapters.forEachIndexed { i, ch ->
                val body = readPlainContent(book, ch)
                if (body.isNotBlank()) {
                    if (stripPlaceholder(body).length >= MIN_REAL_CHAPTER_CHARS) real++
                    append("【本段 ").append(i + 1).append("】《").append(ch.title.trim()).append("》\n")
                    append(body.trim())
                    append("\n\n")
                }
            }
        }.trim()
        block.realChapters = real
    }

    private suspend fun readPlainContent(book: Book, chapter: BookChapter): String {
        var raw = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
        if (!raw.isNullOrBlank() && isReadFailure(raw)) {
            runCatching { BookHelp.delContent(book, chapter) }
            raw = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
            if (!raw.isNullOrBlank() && isReadFailure(raw)) return ""
        }
        if (raw.isNullOrBlank()) return ""
        return runCatching {
            ContentProcessor.get(book).getContent(
                book = book,
                chapter = chapter,
                content = raw,
                includeTitle = false,
                useReplace = false,
                chineseConvert = false,
                reSegment = false,
            ).toString()
        }.getOrDefault(raw).trim()
    }

    private fun isReadFailure(raw: String): Boolean =
        raw.contains("获取本地书籍内容失败") ||
            raw.contains("Permission Denial") ||
            raw.contains("requires that you obtain access")

    private fun stripPlaceholder(body: String): String =
        PLACEHOLDER_REGEX.replace(body, "").replace(Regex("\\s+"), "")

    // ---------------------------------------------------------------------
    // 缓存
    // ---------------------------------------------------------------------

    private suspend fun loadDeltaCache(bookUrl: String): Map<Int, Pair<String, CodexDelta>> {
        val list = runCatching {
            aiArtifactGateway.observeBookArtifacts(bookUrl, TASK_DELTA).first()
        }.getOrDefault(emptyList())
        val out = HashMap<Int, Pair<String, CodexDelta>>()
        list.filter {
            it.status == AiArtifact.STATUS_SUCCESS && it.chapterIndex != null &&
                !it.output.isNullOrBlank() && it.promptHash == VERSION
        }.sortedBy { it.updatedAt }.forEach { art ->
            val idx = art.chapterIndex ?: return@forEach
            val delta = runCatching { codexDeltaFromJson(art.output.orEmpty()) }.getOrNull() ?: return@forEach
            out[idx] = art.contentHash to delta
        }
        return out
    }

    private suspend fun persistDelta(bookUrl: String, block: CodexBlock, modelId: String, delta: CodexDelta) {
        val now = System.currentTimeMillis()
        runCatching {
            aiArtifactGateway.upsertArtifact(
                AiArtifact(
                    id = "${bookUrl}_${TASK_DELTA}_${block.order}",
                    taskType = TASK_DELTA,
                    bookUrl = bookUrl,
                    chapterIndex = block.order,
                    contentHash = block.hashKey(),
                    promptHash = VERSION,
                    modelProfileId = modelId,
                    status = AiArtifact.STATUS_SUCCESS,
                    output = codexDeltaToJson(delta),
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    private suspend fun persistFinal(bookUrl: String, modelId: String, codex: BookCodex) {
        val now = System.currentTimeMillis()
        runCatching {
            aiArtifactGateway.upsertArtifact(
                AiArtifact(
                    id = "${bookUrl}_${TASK_FINAL}",
                    taskType = TASK_FINAL,
                    bookUrl = bookUrl,
                    chapterIndex = codex.analyzedTo,
                    contentHash = AGG_VERSION,
                    promptHash = AGG_VERSION,
                    modelProfileId = modelId,
                    status = AiArtifact.STATUS_SUCCESS,
                    output = codex.toJson(),
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    private suspend fun loadArchive(bookUrl: String): BookArchive? {
        val list = runCatching {
            aiArtifactGateway.observeBookArtifacts(bookUrl, TASK_ARCHIVE_FINAL).first()
        }.getOrDefault(emptyList())
            .filter { it.status == AiArtifact.STATUS_SUCCESS && !it.output.isNullOrBlank() }
        val latest = list.maxByOrNull { it.updatedAt } ?: return null
        return runCatching { BookArchive.fromJson(latest.output.orEmpty()) }.getOrNull()
    }

    // ---------------------------------------------------------------------
    // 补全缓存（codex_enrich）
    // ---------------------------------------------------------------------

    private fun enrichKey(e: CodexEntry): String = MD5Utils.md5Encode(normKey(e.name))

    /** 补全缓存的内容哈希：忽略书架归属与章节字段（离线重聚合时书架尚未回填也能命中）。 */
    private fun entryHash(e: CodexEntry): String =
        MD5Utils.md5Encode(e.copy(shelf = "", firstChapter = 0, chapters = emptyList()).toJson().toString())

    /** 返回 enrichKey → (内容哈希, 补全输出 JSON)。 */
    private suspend fun loadEnrichCache(bookUrl: String): Map<String, Pair<String, String>> {
        val list = runCatching {
            aiArtifactGateway.observeBookArtifacts(bookUrl, TASK_ENRICH).first()
        }.getOrDefault(emptyList())
        val out = HashMap<String, Pair<String, String>>()
        list.filter {
            it.status == AiArtifact.STATUS_SUCCESS && !it.output.isNullOrBlank() && it.promptHash == ENRICH_VERSION
        }.sortedBy { it.updatedAt }.forEach { art ->
            val raw = art.output.orEmpty()
            val parsed = runCatching { CodexEntry.fromJson(JsonParser.parseString(raw).asJsonObject) }.getOrNull() ?: return@forEach
            if (parsed.name.isBlank()) return@forEach
            out[enrichKey(CodexEntry(shelf = parsed.shelf, name = parsed.name))] = art.contentHash to raw
        }
        return out
    }

    private suspend fun persistEnrichCache(bookUrl: String, modelId: String, base: CodexEntry, enriched: CodexEntry) {
        val now = System.currentTimeMillis()
        val key = enrichKey(base)
        runCatching {
            aiArtifactGateway.upsertArtifact(
                AiArtifact(
                    id = "${bookUrl}_${TASK_ENRICH}_$key",
                    taskType = TASK_ENRICH,
                    bookUrl = bookUrl,
                    chapterIndex = null,
                    contentHash = entryHash(base),
                    promptHash = ENRICH_VERSION,
                    modelProfileId = modelId,
                    status = AiArtifact.STATUS_SUCCESS,
                    output = enriched.copy(shelf = base.shelf, name = base.name).toJson().toString(),
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    /** 离线合入补全缓存（命中才合，未命中保持原样等待调 AI）。 */
    private fun applyEnrichCache(bookUrl: String, cache: Map<String, Pair<String, String>>, entries: List<CodexEntry>): List<CodexEntry> {
        if (cache.isEmpty()) return entries
        return entries.map { e ->
            val hit = cache[enrichKey(e)] ?: return@map e
            if (hit.first != entryHash(e)) return@map e
            val enr = runCatching { CodexEntry.fromJson(JsonParser.parseString(hit.second).asJsonObject) }.getOrNull()
                ?: return@map e
            mergeEnriched(e, enr)
        }
    }

    private suspend fun applyEnrichCache(bookUrl: String, entries: List<CodexEntry>): List<CodexEntry> =
        applyEnrichCache(bookUrl, loadEnrichCache(bookUrl), entries)

    // ---------------------------------------------------------------------
    // 抽取
    // ---------------------------------------------------------------------

    private data class KnownHints(
        val names: List<String>,
        var shelves: List<String>,
    )

    private fun knownHints(deltas: List<CodexDelta>): KnownHints {
        val names = LinkedHashSet<String>()
        val shelves = LinkedHashSet<String>()
        deltas.forEach { d ->
            d.entries.forEach { if (it.name.isNotBlank()) names.add(it.name) }
            d.sys?.let { s -> if (s.type != "other") shelves.add(s.type) }
            d.shelves.forEach { shelves.add(it.id) }
        }
        return KnownHints(names.take(50), shelves.map { "$it=${CodexPresets.shelfName(it)}" }.take(10))
    }

    private suspend fun extractBlock(
        preset: AiTaskPresetConfig,
        book: Book,
        block: CodexBlock,
        known: KnownHints,
        template: CodexTemplate,
        lastError: AtomicReference<String?>,
    ): CodexDelta? {
        if (block.text.isBlank()) return CodexDelta(from = block.from, to = block.to)
        var attempt = 0
        var fallback: CodexDelta? = null
        while (attempt < 3) {
            attempt++
            val user = buildString {
                append("《").append(book.name).append("》第 ").append(block.from).append("–").append(block.to)
                    .append(" 章正文（本段共 ").append(block.to - block.from + 1)
                    .append(" 章；每章开头【本段 k】的 k 就是块内章号，取 1 到 ").append(block.to - block.from + 1).append("）：\n")
                if (known.names.isNotEmpty()) {
                    append("（前文已有词条，同名请沿用：").append(known.names.joinToString("、")).append("）\n")
                }
                if (known.shelves.isNotEmpty()) {
                    append("（前文已用书架：").append(known.shelves.joinToString("、")).append("）\n")
                }
                append(block.text.take(MAX_BLOCK_CHARS))
                if (attempt >= 2) {
                    append("\n\n【输出提醒】上一次提取过于简略或不是合法 JSON。请重新通读全文，完整输出 JSON：")
                    append("lib 列出本段出现/补全的所有设定词条（功法/异能/法术/途径/灵兽/副本/规则/强化/怪物等），")
                    append("每条尽量带 ab 能力与 tiers 层次；本段确实没有体系设定就输出 {\"lib\":[]}。只输出 JSON，不要解释。")
                } else {
                    append("\n\n（请完整提取，宁多勿漏；只输出 JSON。）")
                }
            }
            val out = callAi(preset, deltaSystemPrompt(template), user, 3800, lastError) ?: continue
            val delta = parseDelta(out.text, block.from, block.to)
            if (delta != null) {
                if (delta.entries.isNotEmpty() || delta.sys != null || attempt >= 3) return delta
                // 可能是模型偷懒返回空 lib：先兜底，再试一次
                if (fallback == null) fallback = delta
                delay(600L)
                continue
            }
            Log.w(TAG, "block#${block.order} parse fail attempt=$attempt head=${out.text.take(100).replace("\n", " ")}")
            delay(500L)
        }
        return fallback
    }

    private suspend fun enrichBatch(
        preset: AiTaskPresetConfig,
        book: Book,
        system: CodexSystem,
        allNames: List<String>,
        batch: List<CodexEntry>,
        template: CodexTemplate,
        lastError: AtomicReference<String?>,
    ): Map<String, CodexEntry>? {
        val arr = JsonArray()
        batch.forEach { arr.add(compactJson(it)) }
        val user = buildString {
            append("《").append(book.name).append("》\n")
            append("模板：").append(template.name).append("（").append(template.category).append("·").append(template.family).append("）；侧重：").append(template.focus).append("\n")
            append("模板书架：").append(template.shelves.joinToString("、") { "${it.id}=${it.name}（${it.unit}）" }).append("\n")
            append("体系：").append(system.name.ifBlank { CodexPresets.typeLabel(system.type) + "体系" })
                .append("（").append(CodexPresets.typeLabel(system.type)).append("）")
                .append("；主阁名：").append(system.shelfName.ifBlank { CodexPresets.defaultShelfTitle(system.type) })
                .append("；阶梯叫法：").append(system.ladder.ifBlank { CodexPresets.defaultLadder(system.type) }).append("\n")
            if (allNames.isNotEmpty()) {
                append("本书已有词条（关系目标尽量只引用这些名字）：").append(allNames.take(80).joinToString("、")).append("\n")
            }
            append("待补全词条（JSON 数组，n 为词条名，sh 为书架，cat 分类，sum 一句话，ab 能力，tiers 阶梯，ceil 上限，req 条件，ex 题材字段，rel 关系，grp 分组）：\n")
            append(arr.toString())
            append("\n\n请补全上面 ").append(batch.size).append(" 个词条，按相同顺序返回 {\"lib\":[...]}；n 必须与输入完全一致。只输出 JSON。")
        }
        val out = callAi(preset, ENRICH_SYSTEM_PROMPT, user, 3800, lastError) ?: return null
        val json = extractJson(out.text, '{', '}') ?: return null
        val map = LinkedHashMap<String, CodexEntry>()
        jObjectsOf(json, "lib").forEach { o ->
            val e = parseEntry(o, 0) { it } ?: return@forEach
            map[normKey(e.name)] = e
        }
        if (map.isEmpty()) {
            // 兜底：模型直接返回了单个对象或数组
            runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()?.let { root ->
                if (root.has("n")) parseEntry(root, 0) { it }?.let { map[normKey(it.name)] = it }
            }
        }
        return map.ifEmpty { null }
    }

    private fun compactJson(e: CodexEntry): JsonObject = JsonObject().apply {
        addProperty("n", e.name)
        if (e.shelf.isNotBlank()) addProperty("sh", e.shelf)
        if (e.category.isNotBlank()) addProperty("cat", e.category)
        if (e.summary.isNotBlank()) addProperty("sum", e.summary)
        if (e.abilities.isNotEmpty()) add("ab", JsonArray().apply { e.abilities.forEach { add(it.toJson()) } })
        if (e.tiers.isNotEmpty()) add("tiers", JsonArray().apply { e.tiers.forEach { add(it.toJson()) } })
        if (e.ceiling.isNotBlank()) addProperty("ceil", e.ceiling)
        if (e.requirement.isNotBlank()) addProperty("req", e.requirement)
        if (e.extras.isNotEmpty()) add("ex", JsonArray().apply { e.extras.forEach { add(it.toJson()) } })
        if (e.relations.isNotEmpty()) add("rel", JsonArray().apply { e.relations.forEach { add(it.toJson()) } })
        if (e.group.isNotBlank()) addProperty("grp", e.group)
    }

    private suspend fun callAi(
        preset: AiTaskPresetConfig,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        lastError: AtomicReference<String?>?,
    ): AiOutcome? {
        var attempt = 0
        var lastMessage: String? = null
        while (attempt < 2) {
            attempt++
            val request = AiGenerateRequest(
                model = preset.model,
                messages = listOf(
                    AiMessage(AiMessageRole.SYSTEM, systemPrompt),
                    AiMessage(AiMessageRole.USER, userPrompt),
                ),
                params = preset.params.copy(
                    temperature = 0.2f,
                    maxOutputTokens = maxTokens,
                ),
                timeoutMillis = REQUEST_TIMEOUT_MS,
            )
            val result = runCatching { aiTextGateway.generate(request).getOrThrow() }
            val response = result.getOrNull()
            if (response != null && response.text.isNotBlank()) return AiOutcome(response.text)
            val msg = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "AI 返回了空内容"
            Log.w(TAG, "callAi attempt=$attempt failed: ${msg.take(160)}")
            lastMessage = msg
            if (attempt < 2) {
                val rateLimited = msg.contains("429") || msg.contains("rate", true) ||
                    msg.contains("限流") || msg.contains("too many", true)
                delay(if (rateLimited) 5000L else 1500L)
            }
        }
        if (lastMessage != null) lastError?.set(lastMessage)
        return null
    }

    private data class AiOutcome(val text: String)

    private suspend fun resolvePreset(): AiTaskPresetConfig? =
        aiProfileGateway.getTaskPreset(AiTaskType.SUMMARIZE_BOOK)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.RECAP)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.SUMMARIZE_CHAPTER)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.CHAT)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.TRANSLATE_CHAPTER)

    // ---------------------------------------------------------------------
    // delta 解析
    // ---------------------------------------------------------------------

    private fun parseDelta(text: String, from: Int, to: Int): CodexDelta? {
        val json = extractJson(text, '{', '}') ?: return null
        if (!json.contains("\"lib\"") && !json.contains("\"sys\"")) return null
        val span = to - from + 1
        fun clampC(raw: Int): Int = when {
            raw in 1..span -> from + raw - 1
            raw in from..to -> raw
            else -> from
        }
        val sysObj = jObjectsOf(json, "sys").firstOrNull()
        val sys = sysObj?.let { o ->
            CodexSystem(
                type = CodexPresets.normalizeType(o.jStr("t").ifBlank { o.jStr("type") }),
                name = clip(cleanSysText(o.jStr("n").ifBlank { o.jStr("name") }), 30),
                shelfName = clip(cleanSysText(o.jStr("shelf").ifBlank { o.jStr("s") }), 16),
                ladder = clip(cleanSysText(o.jStr("ladder").ifBlank { o.jStr("l") }), 12),
                note = clip(cleanSysText(o.jStr("note")), 80),
            )
        }
        val shelfObjs = if (sysObj != null) jObjectsOf(sysObj.toString(), "shelves") else emptyList()
        val shelves = ArrayList<CodexShelf>()
        (shelfObjs + jObjectsOf(json, "shelves")).forEach { o ->
            val rawId = o.jStr("id").ifBlank { o.jStr("n") }
            val id = CodexPresets.normalizeShelf(rawId)
            if (id.isNotEmpty()) {
                shelves.add(
                    CodexShelf(
                        id = id,
                        name = clip(cleanVal(o.jStr("n")), 12).ifBlank { CodexPresets.shelfName(id) },
                        unit = clip(cleanVal(o.jStr("u")), 8).ifBlank { CodexPresets.shelfUnit(id) },
                        order = o.jInt("o"),
                    )
                )
            }
        }
        val entries = ArrayList<CodexEntry>()
        jObjectsOf(json, "lib").forEach { o ->
            val e = parseEntry(o, from) { c -> clampC(c) } ?: return@forEach
            if (entries.none { normKey(it.name) == normKey(e.name) }) entries.add(e)
        }
        return CodexDelta(
            from = from,
            to = to,
            sys = sys,
            shelves = shelves.distinctBy { it.id },
            entries = entries.take(14),
            skipped = false,
        )
    }

    /** 解析 ex 题材字段：兼容 {"属性":"龙"} / {"k":"属性","v":"龙"} / {"字段":"进化形态","内容":"..."} / 数组。 */
    private fun parseExtras(o: JsonObject): List<CodexExtra> {
        val el = o.get("ex") ?: return emptyList()
        val out = ArrayList<CodexExtra>()
        fun addObj(x: JsonObject) {
            val f = x.jStr("字段").ifBlank { x.jStr("field") }
            val c = x.jStr("内容").ifBlank { x.jStr("content") }
            if (f.isNotBlank() && c.isNotBlank() && f !in EX_JUNK_LABELS) {
                out.add(CodexExtra(f, c))
                return
            }
            val k = x.jStr("k").ifBlank { x.jStr("key") }
            val v = x.jStr("v").ifBlank { x.jStr("value") }
            if (k.isNotBlank() && v.isNotBlank()) {
                if (k !in EX_JUNK_LABELS) out.add(CodexExtra(k, v))
                return
            }
            x.entrySet().forEach { (key, value) ->
                val vv = value.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asString }.getOrNull() }?.trim().orEmpty()
                if (key !in EX_JUNK_LABELS && vv.isNotEmpty()) out.add(CodexExtra(key, vv))
            }
        }
        if (el.isJsonArray) {
            el.asJsonArray.forEach { item -> item.takeIf { it.isJsonObject }?.asJsonObject?.let { addObj(it) } }
        } else if (el.isJsonObject) {
            addObj(el.asJsonObject)
        }
        return out
    }

    private fun parseEntry(o: JsonObject, defaultChapter: Int, clampC: (Int) -> Int): CodexEntry? {
        val rawName = cleanVal(o.jStr("n").ifBlank { o.jStr("name") })
        val name = clip(rawName, 30)
        if (name.isEmpty()) return null
        val base = CodexEntry.fromJson(o)
        val rawC = o.jInt("c")
        val ch = when {
            rawC > 0 -> clampC(rawC)
            defaultChapter > 0 -> defaultChapter
            else -> 0
        }
        val people = base.people.map { p ->
            p.copy(
                who = clip(p.who, 16),
                role = normalizeRole(p.role),
                level = clip(p.level, 16),
                chapter = if (p.chapter > 0) clampC(p.chapter) else ch,
            )
        }
        val abilities = base.abilities.mapNotNull { a ->
            val n = clip(cleanVal(a.name), 16)
            if (n.isEmpty()) null else CodexAbility(n, clip(cleanVal(a.effect), 44), clip(cleanVal(a.cost), 32))
        }.take(12)
        val tiers = base.tiers.mapNotNull { t ->
            val l = clip(cleanVal(t.level), 16)
            if (l.isEmpty()) null else CodexTier(l, clip(cleanVal(t.name), 16), clip(cleanVal(t.effect), 40))
        }.take(16)
        val extras = parseExtras(o).ifEmpty { base.extras }.mapNotNull { x ->
            val k = clip(cleanVal(x.label), 12)
            val v = clip(cleanVal(x.value), 44)
            if (k.isEmpty() || v.isEmpty() || k in EX_JUNK_LABELS) null else CodexExtra(k, v)
        }.distinctBy { it.label }.take(10)
        val relations = base.relations.mapNotNull { r ->
            val type = normalizeRelType(r.type)
            val target = clip(cleanVal(r.target), 30)
            if (target.isEmpty()) null else CodexRelation(type, target, clip(cleanVal(r.note), 30))
        }.take(18)
        return base.copy(
            shelf = CodexPresets.normalizeShelf(o.jStr("sh").ifBlank { o.jStr("shelf") }),
            name = name,
            aliases = base.aliases.map { clip(cleanVal(it), 30) }.filter { it.isNotEmpty() && normKey(it) != normKey(name) }.distinctBy { normKey(it) }.take(6),
            category = cleanCategory(base.category),
            summary = clip(cleanVal(base.summary), 70),
            abilities = abilities,
            tiers = tiers,
            ceiling = clip(cleanVal(base.ceiling), 36),
            requirement = clip(cleanVal(base.requirement), 50),
            extras = extras,
            relations = relations,
            firstChapter = if (ch > 0) ch else 0,
            chapters = if (ch > 0) listOf(ch) else emptyList(),
            people = people,
            group = clip(cleanVal(base.group), 22),
        )
    }

    private fun normalizeRole(raw: String): String {
        val t = raw.trim()
        return when {
            t.isEmpty() -> "习得"
            t.contains("契约") || t.contains("认主") || t.contains("收服") -> "契约"
            t.contains("持有") || t.contains("拥有") || t.contains("携带") -> "持有"
            t.contains("兑换") || t.contains("购买") || t.contains("换取") -> "兑换"
            t.contains("创造") || t.contains("开创") || t.contains("创") -> "创造"
            t.contains("掌握") || t.contains("使用") -> "掌握"
            else -> "习得"
        }
    }

    private fun normalizeRelType(raw: String): String {
        val t = raw.trim()
        return when {
            t.isEmpty() -> "相关"
            t.contains("互换") || t.contains("相邻") || t.contains("转途径") || t.contains("转换") -> "相邻可互换"
            t.contains("进化") || t.contains("演化") || t.contains("蜕变") -> "进化"
            t.contains("前置") || t.contains("基础") || t.contains("入门") -> "前置"
            t.contains("克制") || t.contains("相克") || t.contains("天敌") -> "克制"
            t.contains("同源") || t.contains("同系") || t.contains("同类") -> "同源"
            t.contains("分支") || t.contains("衍生") -> "分支"
            t.contains("所属") || t.contains("隶属") || t.contains("归属") -> "所属"
            t.contains("上下位") || t.contains("上位") || t.contains("下位") -> "上下位"
            t.contains("进阶") || t.contains("后续") || t.contains("升级") -> "进阶"
            else -> "相关"
        }
    }

    // ---------------------------------------------------------------------
    // delta 序列化
    // ---------------------------------------------------------------------

    private fun codexDeltaToJson(d: CodexDelta): String = JsonObject().apply {
        addProperty("from", d.from)
        addProperty("to", d.to)
        d.sys?.let { add("sys", it.toJson()) }
        if (d.shelves.isNotEmpty()) add("shelves", JsonArray().apply { d.shelves.forEach { add(it.toJson()) } })
        add("lib", JsonArray().apply { d.entries.forEach { add(it.toJson()) } })
        if (d.skipped) addProperty("sk", true)
    }.toString()

    private fun codexDeltaFromJson(text: String): CodexDelta? {
        val root = runCatching { JsonParser.parseString(text.trim()).asJsonObject }.getOrNull() ?: return null
        val sys = root.objOf("sys")?.let { CodexSystem.fromJson(it) }
        val shelves = root.arrOf("shelves").mapNotNull { el -> el.takeIf { it.isJsonObject }?.asJsonObject?.let { CodexShelf.fromJson(it) } }
        val entries = root.arrOf("lib").mapNotNull { el -> el.takeIf { it.isJsonObject }?.asJsonObject?.let { CodexEntry.fromJson(it) } }
        return CodexDelta(
            from = root.intOf("from"),
            to = root.intOf("to"),
            sys = sys,
            shelves = shelves,
            entries = entries,
            skipped = root.get("sk")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
        )
    }

    // ---------------------------------------------------------------------
    // 归并（代码折叠 delta → 设定集）
    // ---------------------------------------------------------------------

    private data class Merged(
        val sys: CodexSystem,
        val shelves: List<CodexShelf>,
        val entries: List<CodexEntry>,
    )

    private fun buildMerged(deltas: List<CodexDelta>, archive: BookArchive?, book: Book? = null, template: CodexTemplate? = null): Merged {
        val real = deltas.filter { !it.skipped }.sortedBy { it.from }
        // 1) 体系信息 & 书架线索
        var type = "other"
        val typeVotes = HashMap<String, Int>()
        var sysName = ""
        var shelfTitle = ""
        var ladder = ""
        var note = ""
        val modelShelves = LinkedHashMap<String, CodexShelf>()
        val hintedShelves = LinkedHashSet<String>()
        real.forEach { d ->
            d.shelves.forEach { s ->
                hintedShelves.add(s.id)
                if (!modelShelves.containsKey(s.id)) modelShelves[s.id] = s
            }
            d.sys?.let { s ->
                if (s.type != "other") typeVotes[s.type] = (typeVotes[s.type] ?: 0) + 1
                sysName = pickLong(sysName, cleanSysText(s.name), 30)
                shelfTitle = pickLong(shelfTitle, cleanSysText(s.shelfName), 16)
                ladder = pickLong(ladder, cleanSysText(s.ladder), 12)
                note = pickLong(note, cleanSysText(s.note), 80)
            }
        }
        typeVotes.maxByOrNull { it.value }?.let { type = it.key }

        // 2) 词条归并（同名 / 别名）
        val byKey = LinkedHashMap<String, CodexEntry>()
        fun put(rawIn: CodexEntry) {
            val raw = rawIn.copy(name = rawIn.name.trim())
            val key = normKey(raw.name)
            if (key.isEmpty()) return
            val existingKey = byKey.keys.firstOrNull { k ->
                k == key ||
                    byKey[k]?.aliases?.any { normKey(it) == key } == true ||
                    raw.aliases.any { normKey(it) == k }
            }
            if (existingKey != null) {
                byKey[existingKey] = mergeEntries(byKey[existingKey]!!, raw)
            } else {
                byKey[key] = raw
            }
        }
        real.forEach { d -> d.entries.forEach { put(it) } }

        // 3) 人物档案回填：已记录的功法/本事 → 词条人物；档案里出现而设定集漏掉的 → 补词条
        val list = byKey.values.toMutableList()
        if (archive != null) {
            val index = HashMap<String, Int>()
            list.forEachIndexed { i, e ->
                index[normKey(e.name)] = i
                e.aliases.forEach { a -> index.putIfAbsent(normKey(a), i) }
            }
            archive.characters.forEach { c ->
                c.states.forEach { st ->
                    st.techs.forEach { t ->
                        val nm = t.name.trim()
                        if (nm.isEmpty()) return@forEach
                        val k = normKey(nm)
                        val idx = index[k]
                        val person = CodexPerson(
                            who = c.name,
                            role = "习得",
                            level = t.level.trim(),
                            chapter = t.chapter.coerceAtLeast(0),
                        )
                        if (idx != null) {
                            val cur = list[idx]
                            list[idx] = cur.copy(
                                people = mergePeople(cur.people, listOf(person)),
                                chapters = (cur.chapters + person.chapter).filter { it > 0 }.distinct().sorted(),
                                firstChapter = listOf(cur.firstChapter, person.chapter).filter { it > 0 }.minOrNull() ?: 0,
                                summary = pickLong(cur.summary, t.detail.trim(), 70),
                            )
                        } else {
                            val added = CodexEntry(
                                shelf = "",
                                name = nm,
                                summary = t.detail.trim().take(70),
                                firstChapter = person.chapter,
                                chapters = if (person.chapter > 0) listOf(person.chapter) else emptyList(),
                                people = listOf(person),
                            )
                            index[k] = list.size
                            list.add(added)
                        }
                    }
                }
            }
        }

        // 题材判定：模板优先（AI 定位 + 关键词初判）；无模板时退回关键词计分/模型票选/书架线索
        val inferred = if (template == null) inferTypeByKeywords(
            title = book?.name.orEmpty(),
            intro = book?.intro.orEmpty(),
            body = list.joinToString(" ") { "${it.name} ${it.category} ${it.summary} ${it.group}" } +
                " " + modelShelves.values.joinToString(" ") { it.name },
        ) else null
        val hintedType = when {
            template != null -> template.family
            inferred != null -> inferred
            type != "other" -> type
            else -> CodexPresets.typeFromShelves(hintedShelves)
        }
        val finalType = if (hintedType.isBlank()) "other" else hintedType
        if (inferred != null && inferred != type) {
            Log.i(TAG, "codex type inferred=$inferred (model=$type shelves=$hintedShelves)")
        }
        val defaultName = when {
            template != null && finalType != "other" -> template.name + "体系"
            finalType == "other" -> "综合体系"
            else -> CodexPresets.typeLabel(finalType) + "体系"
        }
        val sys = CodexSystem(
            type = finalType,
            name = sysName.ifBlank { defaultName },
            shelfName = shelfTitle.ifBlank { template?.mainShelf?.name ?: CodexPresets.defaultShelfTitle(finalType) },
            ladder = ladder.ifBlank { template?.ladder ?: CodexPresets.defaultLadder(finalType) },
            note = note,
            template = template?.id ?: "",
        )
        return Merged(sys, modelShelves.values.toList(), list)
    }

    private fun finalize(merged: Merged, entriesInIn: List<CodexEntry>, totalCh: Int, analyzedTo: Int, template: CodexTemplate? = null): BookCodex {
        val sys = merged.sys
        val type = sys.type
        val tpl = template ?: CodexTemplates.byId(sys.template) ?: CodexTemplates.byFamily(type)
        // 清洗：分类占位词回显、地点/人物/势力等纯杂物词条不进设定集
        val hasGearShelf = tpl.hasShelf(CodexPresets.T_DAOJU) || tpl.hasShelf(CodexPresets.T_FABAO) || tpl.hasShelf(CodexPresets.T_DANYAO)
        val shelfNames = tpl.shelves.map { it.name }.toSet()
        val entriesIn = entriesInIn.mapNotNull { raw ->
            val cat = cleanCategory(raw.category)
            val gearCat = hasGearShelf && (cat.contains("道具") || cat.contains("物品") || cat.contains("装备") ||
                cat.contains("材料") || cat.contains("丹药") || cat.contains("法宝") || cat.contains("法宝"))
            val junkCat = (cat in JUNK_CATEGORIES || isJunkCategory(cat)) && !gearCat
            if (junkCat || isJunkEntryName(raw.name)) return@mapNotNull null
            // 词条名就是书架名/阁名（模型把书架释义当词条）→ 丢
            if (raw.name.trim() in shelfNames || raw.name.trim().endsWith("库") && raw.name.trim().length <= 4 && cat.contains("技能") || raw.name.trim()=="道具库" || raw.name.trim()=="技能库") return@mapNotNull null
            // 纯属性条目（如「妖精系」「龙系」 cat=属性）→ 丢（属性写进灵兽 ex 即可）
            if (cat.contains("属性") && (raw.name.trim().endsWith("系") || raw.name.trim() == "属性")) return@mapNotNull null
            raw.copy(category = cat, extras = sanitizeExtras(raw.extras))
        }
        // 书架：以模板书架为准（模板决定本书有哪些阁），词条按模板规则归位
        val shelfMap = LinkedHashMap<String, CodexShelf>()
        tpl.shelves.forEachIndexed { i, s -> shelfMap[s.id] = CodexShelf(s.id, s.name, s.unit, i) }
        val mainId = tpl.mainShelf.id
        val fixed = entriesIn.map { e ->
            var sh = normalizeShelfForTemplate(tpl, e)
            if (sh.isBlank() || !shelfMap.containsKey(sh)) sh = mainId
            e.copy(shelf = sh)
        }
        // 只保留有词条的书架（主架始终保留，若为空在界面上给提示）
        val used = fixed.map { it.shelf }.toSet() + mainId
        val shelves = shelfMap.values.filter { it.id in used }.sortedBy { it.order }.mapIndexed { i, s -> s.copy(order = i) }
        val orderIdx = shelves.associate { it.id to it.order }
        val sorted = fixed.sortedWith(
            compareBy<CodexEntry> { orderIdx[it.shelf] ?: 99 }
                .thenBy { if (it.firstChapter <= 0) Int.MAX_VALUE else it.firstChapter }
                .thenBy { it.name }
        )
        return BookCodex(
            system = sys,
            shelves = shelves,
            entries = sorted,
            analyzedTo = analyzedTo,
            totalChapters = totalCh,
            updatedAt = System.currentTimeMillis(),
        )
    }

    /**
     * 模型/回填给的占位词（把提示词里的字段说明原样回显）一律当空，交给题材兜底命名。
     */
    private fun cleanSysText(raw: String): String {
        val t = cleanVal(raw)
        if (t.isEmpty()) return ""
        if (t in SYS_PLACEHOLDERS) return ""
        if (t.contains("概括本书体系") || t.contains("不超过")) return ""
        if (t.contains("体系名") || t.contains("名称缺失") || t.contains("缺失") || t.contains("未命名") || t.contains("待定")) return ""
        if (t in CodexPresets.SHELF_IDS) return ""
        return t
    }

    /**
     * 词条 category 清洗：模型经常把提示词里的示例说明原样回显（"品阶/属性/系别（不超过8字）"），
     * 或回显书架释义（"灵兽/宠物/精灵/战兽"），一律当空；带括号说明的截掉括号部分。
     */
    private fun cleanCategory(raw: String): String {
        var t = cleanVal(raw)
        if (t.isEmpty()) return ""
        val cut = t.indexOfAny(charArrayOf('（', '('))
        if (cut > 0) t = t.substring(0, cut).trim()
        if (t.contains("不超过")) return ""
        if (t.contains("系别") || t.contains("阶位") || t.contains("类别（")) return ""
        if (t in CAT_PLACEHOLDERS) return ""
        return clip(t, 12)
    }

    /**
     * 按模板（题材变种）做书架归一：模板书架是唯一权威，词条按名称/类别关键词归位。
     *  - 御兽/宝可梦(pet)：灵兽谱(lingshou) / 技能库(jineng) / 道具库(daoju) 三分
     *  - 修仙(xiuxian)：藏经阁(gongfa) / 丹药房(danyao) / 法宝库(fabao) / 妖兽志(guaiwu)
     *  - 诡秘(pathway)：灰雾之上(tujing) / 怪物志(guaiwu) / 封印物库(daoju)
     *  - 无限流/规则怪谈(infinite)：规则录(guize) / 世界志(shijie) / 强化谱(qianghua) / 怪物志(guaiwu)
     */
    private fun normalizeShelfForTemplate(tpl: CodexTemplate, e: CodexEntry): String {
        val sh = e.shelf
        val n = e.name
        val c = e.category
        val key = n + c
        fun pick(vararg ids: String): String = ids.firstOrNull { tpl.hasShelf(it) } ?: tpl.mainShelf.id
        return when (tpl.family) {
            "pet" -> {
                val skill = sh == CodexPresets.T_JINENG || c.contains("技能") || c.contains("招式") || c.contains("绝招") ||
                    c.contains("技能书") || n.endsWith("技能") || n.contains("绝招")
                val item = sh == CodexPresets.T_DAOJU || c.contains("道具") || c.contains("物品") || c.contains("装备") ||
                    c.contains("材料") || c.contains("矿石") || c.contains("药剂") || c.contains("树果") ||
                    c.contains("进化石") || c.contains("道具") || itemName(n)
                val monster = sh == CodexPresets.T_GUAIWU || c.contains("怪物") || c.contains("野生")
                when {
                    monster && tpl.hasShelf(CodexPresets.T_GUAIWU) -> CodexPresets.T_GUAIWU
                    skill -> pick(CodexPresets.T_JINENG, CodexPresets.T_LINGSHOU)
                    item -> pick(CodexPresets.T_DAOJU, CodexPresets.T_LINGSHOU)
                    sh == CodexPresets.T_QIANGHUA -> if (itemName(n)) pick(CodexPresets.T_DAOJU, CodexPresets.T_LINGSHOU) else CodexPresets.T_LINGSHOU
                    else -> CodexPresets.T_LINGSHOU
                }
            }
            "xiuxian" -> {
                val pill = c.contains("丹") || c.contains("药") || n.endsWith("丹") || n.endsWith("丸") ||
                    n.endsWith("散") || n.endsWith("膏") || n.contains("丹方") || n.contains("丹经") || n.contains("药方") || n.contains("灵药")
                val treasure = c.contains("法宝") || c.contains("法器") || c.contains("灵器") || c.contains("兵器") ||
                    c.contains("神兵") || c.contains("符箓") || c.contains("阵") || c.contains("傀儡") ||
                    TREASURE_SUFFIXES.any { n.endsWith(it) }
                val beast = c.contains("妖兽") || c.contains("灵兽") || c.contains("灵宠") || c.contains("魔兽") ||
                    n.endsWith("兽") || n.endsWith("妖")
                when {
                    pill && tpl.hasShelf(CodexPresets.T_DANYAO) -> CodexPresets.T_DANYAO
                    treasure && tpl.hasShelf(CodexPresets.T_FABAO) -> CodexPresets.T_FABAO
                    beast && tpl.hasShelf(CodexPresets.T_GUAIWU) -> CodexPresets.T_GUAIWU
                    sh.isNotBlank() && tpl.hasShelf(sh) -> sh
                    else -> tpl.mainShelf.id
                }
            }
            "martial" -> {
                val treasure = c.contains("兵器") || c.contains("神兵") || c.contains("武器") || c.contains("装备") ||
                    TREASURE_SUFFIXES.any { n.endsWith(it) }
                when {
                    treasure && tpl.hasShelf(CodexPresets.T_FABAO) -> CodexPresets.T_FABAO
                    sh.isNotBlank() && tpl.hasShelf(sh) -> sh
                    else -> tpl.mainShelf.id
                }
            }
            "power" -> {
                val monster = sh == CodexPresets.T_GUAIWU || c.contains("怪物") || c.contains("丧尸") || c.contains("变异兽") ||
                    c.contains("魔兽") || c.contains("诡异") || n.endsWith("兽") || n.endsWith("尸")
                val gear = sh == CodexPresets.T_DAOJU || c.contains("装备") || c.contains("道具") || c.contains("物品") ||
                    c.contains("武器") || c.contains("材料") || c.contains("矿石") || c.contains("药剂") || itemName(n)
                val boost = sh == CodexPresets.T_QIANGHUA || c.contains("强化") || c.contains("血统") || c.contains("血脉") ||
                    c.contains("基因") || c.contains("进化") || c.contains("天赋") || c.contains("技能")
                when {
                    monster && tpl.hasShelf(CodexPresets.T_GUAIWU) -> CodexPresets.T_GUAIWU
                    gear && tpl.hasShelf(CodexPresets.T_DAOJU) -> CodexPresets.T_DAOJU
                    boost && tpl.hasShelf(CodexPresets.T_QIANGHUA) -> CodexPresets.T_QIANGHUA
                    sh.isNotBlank() && tpl.hasShelf(sh) -> sh
                    else -> pick(CodexPresets.T_YINENG, CodexPresets.T_QIANGHUA)
                }
            }
            "magic" -> {
                val monster = sh == CodexPresets.T_GUAIWU || c.contains("怪物") || c.contains("魔物") || c.contains("魔兽") ||
                    c.contains("亡灵") || c.contains("恶魔")
                val gear = sh == CodexPresets.T_DAOJU || c.contains("道具") || c.contains("物品") || c.contains("装备") ||
                    c.contains("材料") || c.contains("魔药") || c.contains("药剂") || c.contains("卷轴") ||
                    c.contains("法杖") || c.contains("魔杖") || itemName(n)
                when {
                    monster && tpl.hasShelf(CodexPresets.T_GUAIWU) -> CodexPresets.T_GUAIWU
                    gear && tpl.hasShelf(CodexPresets.T_DAOJU) -> CodexPresets.T_DAOJU
                    sh.isNotBlank() && tpl.hasShelf(sh) -> sh
                    else -> tpl.mainShelf.id
                }
            }
            "pathway" -> {
                val sealed = sh == CodexPresets.T_DAOJU || c.contains("封印物") || c.contains("神奇物品") ||
                    c.contains("道具") || c.contains("物品") || c.contains("装备")
                val monster = sh == CodexPresets.T_GUAIWU || c.contains("怪物") || c.contains("诡异") || c.contains("邪神")
                val core = key.contains("序列") || key.contains("魔药") || key.contains("途径") || key.contains("非凡") ||
                    key.contains("占卜") || key.contains("仪式")
                when {
                    core -> CodexPresets.T_TUJING
                    sealed -> pick(CodexPresets.T_DAOJU, CodexPresets.T_TUJING)
                    monster -> pick(CodexPresets.T_GUAIWU, CodexPresets.T_TUJING)
                    else -> pick(CodexPresets.T_TUJING, CodexPresets.T_OTHER)
                }
            }
            "infinite" -> {
                val rule = n.startsWith("守则") || n.startsWith("规则") || n.startsWith("禁忌") ||
                    n.startsWith("条例") || n.startsWith("须知") || n.contains("守则：") || n.contains("守则:")
                val catRule = c.contains("规则") || c.contains("禁忌") || c.contains("守则")
                val powerCat = c.contains("天赋") || c.contains("技能") || c.contains("强化") || c.contains("血统") ||
                    c.contains("异能") || c.contains("能力") || c.contains("基因") || c.contains("进化")
                val monster = sh == CodexPresets.T_GUAIWU || c.contains("怪物") || c.contains("诡异") || c.contains("丧尸")
                when {
                    rule || catRule -> pick(CodexPresets.T_GUIZE, CodexPresets.T_SHIJIE)
                    powerCat -> pick(CodexPresets.T_QIANGHUA, CodexPresets.T_SHIJIE)
                    monster -> pick(CodexPresets.T_GUAIWU, CodexPresets.T_QIANGHUA)
                    sh.isNotBlank() && tpl.hasShelf(sh) -> sh
                    else -> pick(CodexPresets.T_SHIJIE, CodexPresets.T_QIANGHUA)
                }
            }
            "system" -> {
                val gear = sh == CodexPresets.T_DAOJU || c.contains("道具") || c.contains("装备") || c.contains("物品")
                if (gear && tpl.hasShelf(CodexPresets.T_DAOJU)) CodexPresets.T_DAOJU
                else pick(CodexPresets.T_QIANGHUA, CodexPresets.T_OTHER)
            }
            else -> pick(sh, CodexPresets.T_OTHER)
        }
    }

    /** 清洗 ex 题材字段（历史缓存里可能残留 "字段"/"内容"/"k"/"v" 占位键，成对还原为真实字段）。 */
    private fun sanitizeExtras(list: List<CodexExtra>): List<CodexExtra> {
        if (list.isEmpty()) return emptyList()
        val out = ArrayList<CodexExtra>()
        var pending: String? = null
        list.forEach { x ->
            val k = x.label.trim()
            val v = x.value.trim()
            when {
                k == "字段" || k == "字段名" || k == "field" -> pending = v
                k == "内容" || k == "value" || k == "content" || k == "v" -> {
                    val f = pending
                    if (!f.isNullOrBlank() && v.isNotBlank() && f !in EX_JUNK_LABELS) {
                        out.add(CodexExtra(clip(f, 12), clip(v, 44)))
                    }
                    pending = null
                }
                k == "k" || k == "key" -> pending = v
                k !in EX_JUNK_LABELS && v.isNotBlank() -> out.add(CodexExtra(clip(k, 12), clip(v, 44)))
            }
        }
        return out.distinctBy { it.label }.take(10)
    }

    private fun itemName(nameIn: String): Boolean {
        val n = nameIn.trim()
        if (n.isEmpty()) return false
        if (n.endsWith("石") && n.length <= 6) return true
        return ITEM_NAME_WORDS.any { n.contains(it) }
    }

    /** 类别里带这些字眼的都是非力量体系的杂物（商店/赛事/考核/画作等）。 */
    private fun isJunkCategory(cat: String): Boolean {
        if (cat.isBlank()) return false
        return JUNK_CAT_WORDS.any { cat.contains(it) }
    }

    /** 词条名明显是地点/店铺/赛事/考核/画作等杂物 → 不进设定集。 */
    private fun isJunkEntryName(nameIn: String): Boolean {
        val n = nameIn.trim()
        if (n.isEmpty()) return false
        if (n.length >= 3 && JUNK_NAME_WORDS.any { n.contains(it) }) return true
        return n.length >= 3 && JUNK_NAME_SUFFIXES.any { n.endsWith(it) }
    }

    /** 按书名/简介/已抽词条文本做题材关键词计分；拿不准返回 null。 */
    private fun inferTypeByKeywords(title: String, intro: String, body: String): String? {
        val t = title.lowercase()
        val i = intro.lowercase()
        val b = body.lowercase()
        if (t.isBlank() && i.isBlank() && b.isBlank()) return null
        var best: String? = null
        var bestScore = 0
        var second = 0
        for ((type, kws) in TYPE_KEYWORDS) {
            var score = 0
            for (kw in kws) {
                if (t.contains(kw)) score += 3
                if (i.contains(kw)) score += 2
                if (b.contains(kw)) score += 1
            }
            if (score > bestScore) {
                second = bestScore
                bestScore = score
                best = type
            } else if (score > second) {
                second = score
            }
        }
        return if (bestScore >= 3 && bestScore > second) best else null
    }

    // ---------------------------------------------------------------------
    // 题材模板：AI 先定位模板（变种级），再按模板书架抽取
    // ---------------------------------------------------------------------

    private fun keywordTemplate(book: Book): CodexTemplate? =
        CodexTemplates.match(book.name.orEmpty(), book.intro.orEmpty())?.first

    private suspend fun loadCachedTemplate(bookUrl: String): CodexTemplate? {
        val list = runCatching { aiArtifactGateway.observeBookArtifacts(bookUrl, TASK_TPL).first() }
            .getOrDefault(emptyList())
        val hit = list.filter {
            it.status == AiArtifact.STATUS_SUCCESS && !it.output.isNullOrBlank() && it.promptHash == VERSION
        }.maxByOrNull { it.updatedAt } ?: return null
        return CodexTemplates.byId(hit.output.orEmpty().trim())
    }

    private suspend fun persistTemplate(bookUrl: String, modelId: String, tpl: CodexTemplate) {
        val now = System.currentTimeMillis()
        runCatching {
            aiArtifactGateway.upsertArtifact(
                AiArtifact(
                    id = "${bookUrl}_${TASK_TPL}",
                    taskType = TASK_TPL,
                    bookUrl = bookUrl,
                    chapterIndex = null,
                    contentHash = tpl.id,
                    promptHash = VERSION,
                    modelProfileId = modelId,
                    status = AiArtifact.STATUS_SUCCESS,
                    output = tpl.id,
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    /** AI 定位模板（一次调用，缓存到 codex_tpl）；失败退回关键词初判/通用模板。 */
    private suspend fun chooseTemplate(
        preset: AiTaskPresetConfig,
        book: Book,
        excerpt: String,
        lastError: AtomicReference<String?>?,
    ): CodexTemplate {
        loadCachedTemplate(book.bookUrl)?.let { return it }
        val kw = keywordTemplate(book)
        val picked = classifyTemplateByAi(preset, book, excerpt, kw, lastError) ?: kw ?: CodexTemplates.FALLBACK
        persistTemplate(book.bookUrl, preset.model.id, picked)
        Log.i(TAG, "template=${picked.id} name=${picked.name} family=${picked.family} kw=${kw?.id ?: "-"}")
        return picked
    }

    private suspend fun classifyTemplateByAi(
        preset: AiTaskPresetConfig,
        book: Book,
        excerpt: String,
        kw: CodexTemplate?,
        lastError: AtomicReference<String?>?,
    ): CodexTemplate? {
        val sys = buildString {
            append("你是小说题材分类编辑。根据书名、简介和正文开头，从下面【设定集模板】里选出最匹配的一个（变种级）。")
            append("只输出 JSON：{\"tpl\":\"模板id\"}，不要解释。\n")
            append("模板列表（id|名称|大类|关键词）：\n")
            CodexTemplates.ALL.forEach { t ->
                append(t.id).append("|").append(t.name).append("|").append(t.category).append("|")
                append(t.keywords.take(6).joinToString("/")).append("\n")
            }
        }
        val user = buildString {
            append("书名：").append(book.name).append("\n")
            if (book.author.isNotBlank()) append("作者：").append(book.author).append("\n")
            append("简介：").append(book.intro.orEmpty().take(400).ifBlank { "（无）" }).append("\n")
            if (kw != null) append("关键词初判：").append(kw.id).append("（").append(kw.name).append("）\n")
            if (excerpt.isNotBlank()) append("正文开头：\n").append(excerpt.take(1200)).append("\n")
            append("只输出 JSON。")
        }
        val out = callAi(preset, sys, user, 200, lastError) ?: return null
        val text = out.text
        val m = Regex("\"tpl\"\\s*:\\s*\"([a-z0-9_]+)\"").find(text)
        val id = m?.groupValues?.get(1) ?: CodexTemplates.ALL.firstOrNull { text.contains(it.id) }?.id
        return id?.let { CodexTemplates.byId(it) }
    }

    /** 按模板拼块抽取系统提示词：模板决定书架清单、体系类型、阶梯叫法与抽取侧重。 */
    private fun deltaSystemPrompt(tpl: CodexTemplate): String = buildString {
        append("你是小说设定集的资料员。下面会给你一部小说的一段正文，每章以【本段 k】《章节标题》开头，k 是这块里的章号（1、2、3…）。\n")
        append("请只提取这段正文里明确写到的「力量体系设定词条」，输出一个 JSON 对象（不要 markdown 代码块、不要任何解释）。\n\n")
        append("【本书模板】").append(tpl.name).append("（大类：").append(tpl.category).append("，体系类型：").append(tpl.family).append("）\n")
        append("抽取侧重：").append(tpl.focus).append("\n")
        append("本书只用以下书架（sh 只能从里面选，主书架是 ").append(tpl.mainShelf.id).append("）：\n")
        tpl.shelves.forEach { s ->
            append("- ").append(s.id).append("：").append(s.name).append("（").append(s.unit).append("）——").append(s.hint).append("\n")
        }
        append("普通人物、地名、门派势力、商铺、剧情事件不要抽（由别的流程负责）。每块最多 12 条；同一词条本块多次出现合并成一条。\n\n")
        append(DELTA_FORMAT)
        append("\n\n硬性规则：\n")
        append("1. c 与 ppl.c 填该章开头【本段 k】里的 k（1 到本段章数），不要填章节标题里的数字。\n")
        append("2. 只写正文里明确写到的内容，禁止编造；原文没写的能力/上限/条件就省略对应字段，不要写「未知/无/暂无」。\n")
        append("3. sys 每块都必须输出：t 固定填 ").append(tpl.family)
            .append("；shelf 填主阁名「").append(tpl.mainShelf.name)
            .append("」；ladder 填「").append(tpl.ladder)
            .append("」；shelves 数组按上面书架清单给（id 从清单里选）。\n")
        append("4. tiers 写成长阶梯（功法层数、途径序列、宠物进化阶段、异能等阶、武学境界），按从低到高；原文没点到具体层次就不要凭空补数字。\n")
        append("5. ab 每条词条本段最多列 4 条能力；e/k 原文没写就省略对应字段。\n")
        append("5.1 书架必须严格贴合本书模板：sh 只能填上面清单中的 id，跨模板的书架一律不要用；拿不准就放主书架 ").append(tpl.mainShelf.id).append("。\n")
        append("5.2 cat 只写真实类别词（2-6字，如 功法、剑法、异能、法术、魔药、序列、灵兽、技能、道具、丹药、法宝、规则、副本、怪物），不要写括号说明。\n")
        append("6. rel 的 t 只能从词表里原样选一个；to 写目标词条名（前文已有的尽量沿用前文名字）。相邻途径互换写 t=相邻可互换，note 写可互换条件（原文写了才写）。进化链写 t=进化。\n")
        append("7. ppl 只写本段明确提到的学习者/持有者/契约者/兑换者/创造者；lv 写当时层次。\n")
        append("8. 题材字段用 ex：灵兽/宠物写 属性/系别/特性/进化形态/弱点；技能写 威力/命中/消耗/学习方式；道具写 用途/来源/效果；副本写 类型/难度/人数/通关条件；规则写 触发条件/违反后果；强化写 来源/副作用。ex 的键必须是具体字段名（如 属性、特性、进化形态），禁止用「字段」「内容」「k」「v」当键名。宠物类书：灵兽、技能、道具必须是三个独立词条，分别放灵兽谱(lingshou)、技能库(jineng)、道具库(daoju)；招式/技能单独成条并以招式名为词条名（不要建「技能库」「道具库」这种词条）。\n")
        append("9. 所有文字用简体中文；输出必须是完整合法的 JSON（以 { 开头、以 } 结尾）。本段确实没有体系设定时输出 {\"lib\":[]}。")
    }

    // ---- 词条合并 ----

    private fun mergeEntries(old: CodexEntry, new: CodexEntry): CodexEntry = old.copy(
        shelf = old.shelf.ifBlank { new.shelf },
        name = old.name.ifBlank { new.name },
        aliases = (old.aliases + new.aliases)
            .map { it.trim() }
            .filter { it.isNotEmpty() && normKey(it) != normKey(old.name) }
            .distinctBy { normKey(it) }
            .take(6),
        category = pickLong(old.category, new.category, 12),
        summary = pickLong(old.summary, new.summary, 80),
        abilities = mergeAbilities(old.abilities, new.abilities),
        tiers = mergeTiers(old.tiers, new.tiers),
        ceiling = pickLong(old.ceiling, new.ceiling, 44),
        requirement = pickLong(old.requirement, new.requirement, 60),
        extras = mergeExtras(old.extras, new.extras),
        relations = mergeRelations(old.relations, new.relations),
        firstChapter = listOf(old.firstChapter, new.firstChapter).filter { it > 0 }.minOrNull() ?: 0,
        chapters = (old.chapters + new.chapters).filter { it > 0 }.distinct().sorted(),
        people = mergePeople(old.people, new.people),
        group = pickLong(old.group, new.group, 24),
    )

    private fun mergeEnriched(base: CodexEntry, enr: CodexEntry): CodexEntry {
        val m = mergeEntries(base, enr.copy(shelf = base.shelf, name = base.name, firstChapter = 0, chapters = emptyList()))
        return m.copy(firstChapter = base.firstChapter, chapters = base.chapters)
    }

    private fun mergeAbilities(old: List<CodexAbility>, new: List<CodexAbility>): List<CodexAbility> {
        val map = LinkedHashMap<String, CodexAbility>()
        (old + new).forEach { ab ->
            val k = normKey(ab.name)
            if (k.isEmpty()) return@forEach
            val cur = map[k]
            if (cur == null) {
                map[k] = ab
            } else {
                map[k] = cur.copy(
                    effect = pickLong(cur.effect, ab.effect, 48),
                    cost = pickLong(cur.cost, ab.cost, 36),
                )
            }
        }
        return map.values.take(16)
    }

    private fun mergeTiers(old: List<CodexTier>, new: List<CodexTier>): List<CodexTier> {
        if (old.isEmpty() && new.isEmpty()) return emptyList()
        val map = LinkedHashMap<String, CodexTier>()
        val baseOrder = if (new.size >= old.size) new else old
        val extraOrder = if (new.size >= old.size) old else new
        (baseOrder + extraOrder).forEach { t ->
            val k = normKey(t.level)
            if (k.isEmpty()) return@forEach
            val cur = map[k]
            map[k] = if (cur == null) t else cur.copy(
                name = pickLong(cur.name, t.name, 18),
                effect = pickLong(cur.effect, t.effect, 44),
            )
        }
        return sortTiers(map.values.toList()).take(20)
    }

    private fun sortTiers(list: List<CodexTier>): List<CodexTier> {
        if (list.size <= 1) return list
        val nums = list.map { tierNumber(it.level) }
        return when {
            nums.all { it != null } && list.all { it.level.contains("序列") } ->
                list.sortedByDescending { tierNumber(it.level) ?: 0 }
            nums.all { it != null } -> list.sortedBy { tierNumber(it.level) ?: 0 }
            else -> list
        }
    }

    private fun tierNumber(level: String): Int? {
        Regex("(\\d+)").find(level)?.let { return it.groupValues[1].toIntOrNull() }
        val cn = "零一二三四五六七八九"
        val m = Regex("[一二三四五六七八九十]+").find(level) ?: return null
        val s = m.value
        if (s == "十") return 10
        if (s.startsWith("十")) return 10 + (cn.indexOf(s.getOrNull(1) ?: return 1))
        val tens = cn.indexOf(s[0])
        if (s.length >= 2 && s[1] == '十') {
            val base = if (tens <= 0) 1 else tens
            val ones = if (s.length >= 3) cn.indexOf(s[2]).coerceAtLeast(0) else 0
            return base * 10 + ones
        }
        return if (tens > 0) tens else null
    }

    private fun mergeExtras(old: List<CodexExtra>, new: List<CodexExtra>): List<CodexExtra> {
        val map = LinkedHashMap<String, CodexExtra>()
        (old + new).forEach { x ->
            val k = normKey(x.label)
            if (k.isEmpty()) return@forEach
            val cur = map[k]
            map[k] = if (cur == null) x else cur.copy(value = pickLong(cur.value, x.value, 46))
        }
        return map.values.take(10)
    }

    private fun mergeRelations(old: List<CodexRelation>, new: List<CodexRelation>): List<CodexRelation> {
        val map = LinkedHashMap<String, CodexRelation>()
        (old + new).forEach { r ->
            val target = r.target.trim()
            if (target.isEmpty()) return@forEach
            val k = r.type + "|" + normKey(target)
            val cur = map[k]
            map[k] = if (cur == null) r.copy(target = target) else cur.copy(
                target = cur.target.ifBlank { target },
                note = pickLong(cur.note, r.note, 32),
            )
        }
        return map.values.take(24)
    }

    private fun mergePeople(old: List<CodexPerson>, new: List<CodexPerson>): List<CodexPerson> {
        val map = LinkedHashMap<String, CodexPerson>()
        (old + new).forEach { p ->
            val who = p.who.trim()
            if (who.isEmpty()) return@forEach
            val k = normKey(who)
            val cur = map[k]
            map[k] = if (cur == null) p.copy(who = who) else cur.copy(
                role = cur.role.ifBlank { p.role },
                level = pickLong(cur.level, p.level, 18),
                chapter = maxOf(cur.chapter, p.chapter),
            )
        }
        return map.values.take(24)
    }

    private fun pickLong(old: String, new: String, cap: Int): String {
        val o = old.trim()
        val n = new.trim()
        val winner = when {
            n.isEmpty() -> o
            o.isEmpty() -> n
            n.length > o.length -> n
            else -> o
        }
        return clip(winner, cap)
    }

    private fun cleanVal(raw: String): String {
        val t = raw.trim().trim('。', '，', ',', '.')
        if (t.isEmpty()) return ""
        if (t in EMPTY_VALS) return ""
        if (t.startsWith("未知")) return ""
        return t
    }

    private fun clip(s: String, max: Int): String = if (s.length <= max) s else s.take(max)

    private fun normKey(name: String): String =
        name.trim().trim('《', '》', '「', '」', '“', '”', '"', '\'', '·', '。', '，', ',', '.', '、', ' ')
            .replace(Regex("\\s+"), "")
            .lowercase()

    // ---------------------------------------------------------------------
    // JSON 解析工具（宽松：容忍尾逗号、重复键、截断）
    // ---------------------------------------------------------------------

    private fun JsonObject.jStr(key: String): String {
        val el = get(key) ?: return ""
        if (el.isJsonNull) return ""
        return runCatching { el.asString }.getOrDefault("").trim()
    }

    private fun JsonObject.jInt(key: String): Int {
        val el = get(key) ?: return 0
        if (el.isJsonNull) return 0
        return runCatching { el.asInt }.getOrDefault(0)
    }

    private fun JsonObject.objOf(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.arrOf(key: String): List<JsonElement> {
        val el = get(key) ?: return emptyList()
        if (!el.isJsonArray) return emptyList()
        return runCatching { el.asJsonArray.toList() }.getOrDefault(emptyList())
    }

    private fun JsonObject.intOf(key: String): Int = jInt(key)

    private fun extractJson(text: String, open: Char, close: Char): String? {
        val s = text.indexOf(open)
        if (s < 0) return null
        val e = text.lastIndexOf(close)
        if (e <= s) return null
        return text.substring(s, e + 1)
    }

    private fun jObjectsOf(json: String, key: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        var idx = 0
        val needle = "\"$key\""
        while (true) {
            val p = json.indexOf(needle, idx)
            if (p < 0) break
            idx = p + needle.length
            var q = idx
            while (q < json.length && json[q].isWhitespace()) q++
            if (q >= json.length || json[q] != ':') continue
            q++
            while (q < json.length && json[q].isWhitespace()) q++
            if (q >= json.length) continue
            when (json[q]) {
                '[' -> {
                    var depth = 0
                    var inS = false
                    var esc = false
                    var i = q
                    var end = json.length
                    while (i < json.length) {
                        val ch = json[i]
                        if (inS) {
                            if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inS = false
                        } else when (ch) {
                            '"' -> inS = true
                            '[' -> depth++
                            ']' -> {
                                depth--
                                if (depth == 0) {
                                    end = i
                                    break
                                }
                            }
                        }
                        i++
                    }
                    out.addAll(splitTopObjects(json.substring(q + 1, end)))
                }
                '{' -> {
                    val obj = scanObject(json, q)
                    if (obj != null) parseLooseObj(obj)?.let { out.add(it) }
                }
                else -> {}
            }
        }
        return out
    }

    private fun scanObject(s: String, start: Int): String? {
        var depth = 0
        var inS = false
        var esc = false
        var i = start
        while (i < s.length) {
            val ch = s[i]
            if (inS) {
                if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inS = false
            } else when (ch) {
                '"' -> inS = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return s.substring(start, i + 1)
                }
            }
            i++
        }
        return if (i > start) s.substring(start) else null
    }

    private fun splitTopObjects(content: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        var depth = 0
        var inS = false
        var esc = false
        var start = -1
        var i = 0
        while (i < content.length) {
            val ch = content[i]
            if (inS) {
                if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inS = false
            } else when (ch) {
                '"' -> inS = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && start >= 0) {
                            parseLooseObj(content.substring(start, i + 1))?.let { out.add(it) }
                            start = -1
                        }
                    }
                }
            }
            i++
        }
        if (depth > 0 && start >= 0) parseLooseObj(content.substring(start))?.let { out.add(it) }
        return out
    }

    private fun parseLooseObj(raw: String): JsonObject? {
        val t = raw.trim()
        if (t.isEmpty() || t[0] != '{') return null
        return parseLenient(t)
    }

    private fun parseLenient(json: String): JsonObject? {
        runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()?.let { return it }
        var s = json.trimEnd()
        while (s.isNotEmpty() && (s.endsWith(",") || s.endsWith(":") || s.endsWith("[") || s.endsWith("{"))) {
            s = s.dropLast(1).trimEnd()
        }
        var inStr = false
        var esc = false
        val stack = ArrayList<Char>()
        for (ch in s) {
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
            } else {
                when (ch) {
                    '"' -> inStr = true
                    '{' -> stack.add('}')
                    '[' -> stack.add(']')
                    '}', ']' -> if (stack.isNotEmpty() && stack.last() == ch) stack.removeAt(stack.lastIndex)
                }
            }
        }
        var t = s
        if (inStr) t += "\""
        var prevBody = t
        for (cut in intArrayOf(0, 1, 2, 3)) {
            var body = prevBody
            if (cut > 0) {
                var idx = body.length - 1
                var found = -1
                while (idx >= 0) {
                    val c = body[idx]
                    if (c == ',') {
                        found = idx
                        break
                    }
                    idx--
                }
                if (found < 0) break
                body = body.substring(0, found)
                prevBody = body
            }
            var b = body.trimEnd()
            while (b.endsWith(",") || b.endsWith(":") || b.endsWith("[")) b = b.dropLast(1).trimEnd()
            var inS = false
            var es = false
            val st = ArrayList<Char>()
            for (ch in b) {
                if (inS) {
                    if (es) es = false else if (ch == '\\') es = true else if (ch == '"') inS = false
                } else {
                    when (ch) {
                        '"' -> inS = true
                        '{' -> st.add('}')
                        '[' -> st.add(']')
                        '}', ']' -> if (st.isNotEmpty() && st.last() == ch) st.removeAt(st.lastIndex)
                    }
                }
            }
            val sb = StringBuilder(b)
            if (inS) sb.append('"')
            for (i in st.indices.reversed()) sb.append(st[i])
            runCatching { JsonParser.parseString(sb.toString()).asJsonObject }.getOrNull()?.let { return it }
        }
        return null
    }

    // ---------------------------------------------------------------------
    // delta 结构（块级抽取结果）
    // ---------------------------------------------------------------------

    private data class CodexDelta(
        val from: Int = 0,
        val to: Int = 0,
        val sys: CodexSystem? = null,
        val shelves: List<CodexShelf> = emptyList(),
        val entries: List<CodexEntry> = emptyList(),
        val skipped: Boolean = false,
    )

    companion object {
        private const val TAG = "WBCodex"
        const val TASK_FINAL = "codex_final"
        private const val TASK_DELTA = "codex_delta"
        private const val TASK_ENRICH = "codex_enrich"
        private const val TASK_TPL = "codex_tpl"
        private const val TASK_ARCHIVE_FINAL = "archive_final"
        const val VERSION = "codex_v3"
        const val AGG_VERSION = "codex_agg_v8"
        private const val ENRICH_VERSION = "codex_enrich_v3"
        private const val BLOCK_CHAPTERS = 10
        private const val MIN_BLOCK_CHARS = 800
        private const val MIN_REAL_CHAPTER_CHARS = 100
        private const val MAX_BLOCK_CHARS = 30_000
        private const val REQUEST_TIMEOUT_MS = 180_000L
        private const val ENRICH_BATCH = 10
        private const val MAX_ENRICH_BATCHES = 16

        private val PLACEHOLDER_REGEX = Regex(
            "本章内容暂不可用|本章内容暂时不可用|本章节内容暂不可用|本章内容正在手打中?|本章内容正在更新中?|" +
                "本章节内容正在手打中?|内容正在更新中?|本章尚未发布|本章内容缺失|内容加载失败|请稍后刷新|敬请期待",
        )
        private val EMPTY_VALS = setOf("无", "暂无", "未知", "未提及", "没有", "none", "null", "n/a", "-", "—", "／", "/", "？", "?")
        private val SYS_PLACEHOLDERS = setOf(
            "体系名", "体系名称", "题材阁名", "阁名", "阶梯叫法", "一句话概括本书体系", "概括本书体系",
            "体系", "xx", "xxx", "示例", "名称", "描述", "简介", "可空", "体系名缺失", "名称缺失",
        )
        /** ex 的占位键名（模型把提示词示例的「字段/内容/k/v」原样回显）。 */
        private val EX_JUNK_LABELS = setOf("字段", "内容", "k", "v", "key", "value", "field", "content", "键", "值", "字段名", "名称", "名字")
        private val CAT_PLACEHOLDERS = setOf(
            "品阶/属性/系别", "分类/品阶/属性/系别", "分类/品阶/属性/系别/阶位", "分类/品阶",
            "灵兽/宠物/精灵/战兽", "规则/禁忌/怪谈守则", "其他体系设定", "其它体系设定",
            "层次/阶段", "品阶", "分类",
        )
        /** 模型越界抽到的纯杂物词条（地点/人物/势力等），不属于力量体系设定。 */
        private val JUNK_CATEGORIES = setOf(
            "地点", "人物", "角色", "组织", "势力", "门派", "事件", "剧情", "国家",
            "商店", "商铺", "店铺", "典当行", "秘籍商店", "物品", "普通物品", "画作", "赛事", "大会", "考核",
        )
        /** 类别含这些词 → 杂物词条。 */
        private val JUNK_CAT_WORDS = listOf(
            "商店", "商铺", "店铺", "典当", "地标", "地点", "城市", "城镇", "景点", "势力", "门派", "宗门",
            "组织", "角色", "人物", "剧情", "事件", "物品", "杂物", "赛事", "大会", "考核", "画作",
        )
        /** 词条名含这些词 → 店铺/赛事/考核/画作等杂物。 */
        private val JUNK_NAME_WORDS = listOf(
            "典当行", "当铺", "拍卖行", "商铺", "商店", "市集", "坊市", "交易所", "交易市场", "考核", "大赛", "大会", "赛事", "画作",
        )
        /** 词条名以这些地点/组织后缀结尾 → 杂物（功法/法术/异能名不会以这些结尾）。 */
        private val JUNK_NAME_SUFFIXES = listOf(
            "阁", "楼", "堂", "殿", "院", "宗", "门", "派", "城", "镇", "村", "山", "谷", "峰", "洞", "岛", "洲", "行", "会",
        )
        /** 题材关键词表（书名命中权重 3、简介 2、词条文本 1）。 */
        private val TYPE_KEYWORDS: List<Pair<String, List<String>>> = listOf(
            "pathway" to listOf("诡秘", "序列", "魔药", "非凡", "神之途径", "途径", "占卜", "封印物", "扮演法", "愚者"),
            "infinite" to listOf("副本", "规则怪谈", "怪谈", "无限流", "主神空间", "轮回者", "通关", "玩家"),
            "pet" to listOf("宝可梦", "训练家", "精灵球", "精灵", "灵兽", "御兽", "契约兽", "宠物", "进化"),
            "magic" to listOf("魔法", "法师", "巫师", "奥术", "冥想", "魔力", "咒语", "施法", "魔导"),
            "power" to listOf("异能", "觉醒", "超能力", "超能", "雷系", "电系", "念力", "精神系", "异能者"),
            "martial" to listOf("武道", "武学", "内力", "武者", "武技", "宗师", "拳法", "刀法", "真气"),
            "xiuxian" to listOf(
                "修仙", "修真", "仙侠", "宗门", "练气", "炼气", "筑基", "金丹", "元婴", "灵根", "灵石",
                "丹药", "功法", "飞剑", "老祖", "修仙者", "剑法", "剑道", "仙门", "道宗", "炼丹", "炼器", "符箓",
            ),
        )
        /** 词条名含这些词 → 道具/装备类（御兽三分时归道具库）。 */
        private val ITEM_NAME_WORDS = listOf(
            "之石", "进化石", "mega石", "MEGA石", "能量方块", "学习机", "招式学习器", "精灵球", "树果", "糖果",
            "药剂", "药水", "护具", "披风", "眼镜", "羽毛", "骨头", "种子", "电池", "饮料", "食物", "零食", "饼干",
            "化石", "碎片", "结晶", "矿石", "宝珠", "卷轴", "法杖", "魔杖", "护符", "徽章", "药丸", "丹药",
        )
        /** 词条名以这些字结尾 → 法宝/神兵类。 */
        private val TREASURE_SUFFIXES = listOf(
            "剑", "刀", "枪", "戟", "斧", "锤", "钟", "塔", "鼎", "印", "幡", "镜", "珠", "盘", "旗", "令",
            "符", "舟", "镯", "戒", "甲", "弓", "鞭", "扇", "索", "袋", "环", "钗",
        )

        private val DELTA_FORMAT = """
输出格式（键名固定）：
{"sys":{"t":"体系类型","n":"体系名","shelf":"主阁名","ladder":"阶梯叫法","note":"一句话概括本书体系","shelves":[{"id":"书架id","n":"书架名","u":"单位"}]},
 "lib":[{"n":"词条名","sh":"书架id","cat":"类别","sum":"一句话定位（不超过30字）","c":章号,
   "ab":[{"n":"能力名","e":"效果（不超过25字）","k":"代价/限制（可省略）"}],
   "tiers":[{"l":"层次/序列/阶段","n":"该层名称（可省略）","e":"该层效果（可省略）"}],
   "ceil":"能修炼到哪一步/最高上限（不超过20字，可省略）",
   "req":"修炼/学习/使用条件或代价（不超过25字，可省略）",
   "ex":{"属性":"龙"},
   "rel":[{"t":"前置|进阶|进化|相邻可互换|克制|同源|分支|所属|上下位","to":"目标词条名","note":"关系说明（可省略）"}],
   "ppl":[{"w":"人名","r":"习得|持有|契约|兑换|掌握|创造","lv":"层次/阶段","c":章号}],
   "grp":"所属分组（相邻途径组/宗门/学派/属性系，可省略）"}]}
""".trimIndent()

        private val ENRICH_SYSTEM_PROMPT = """
你是小说设定集的主编。下面会给你一部小说的力量体系信息，以及一批已从正文抽取出的词条（可能残缺）。
请依据词条已有信息与该书公认设定，补全每个词条的设定，输出一个 JSON 对象（不要 markdown 代码块、不要任何解释）。

输出格式（键名固定，n 必须与输入完全一致、顺序一致）：
{"lib":[{"n":"词条名","sh":"书架id","cat":"类别（2-6字，如 功法/剑法/序列/魔药/异能/法术/灵兽/技能/规则/副本/怪物；禁止照抄这段括号说明）","sum":"一句话定位（20-40字）",
 "ab":[{"n":"能力名","e":"效果（10-30字）","k":"代价或限制（可省略）"}],
 "tiers":[{"l":"层次/阶段（如 第一层 / 序列9 / 一阶 / 幼年期）","n":"该层称号（可省略）","e":"该层效果（可省略，10-25字）"}],
 "ceil":"能修炼到哪一步/最高上限（10-20字）",
 "req":"修炼/学习/使用条件或代价（10-25字）",
 "ex":{"属性":"火"},
 "rel":[{"t":"前置|进阶|进化|相邻可互换|克制|同源|分支|所属|上下位","to":"本书其它词条名","note":"关系说明（可省略，不超过16字）"}],
 "grp":"所属分组（相邻途径组/宗门/学派/属性系，可省略）"}]}

规则：
1. 优先使用词条已有信息与原文可确认的内容；对公认设定可补全，但不能确定就留空，禁止杜撰；字段没内容就省略，不要写「未知/无/暂无」。
2. ab 尽量列全（每词条最多 8 条）：功法/异能/法术/途径/宠物技能写能力名+效果；原文写了代价或限制就写 k。
3. 有成长阶梯的（功法层数 / 途径序列9→0 / 宠物进化阶段 / 异能等阶 / 血脉阶位）用 tiers 从低到高写全；没有阶梯的（副本、规则、怪物）省略 tiers。
4. ceil 写「能修炼到哪一步」（如「最高第九层，对应筑基圆满」「序列0 真神」）；req 写条件代价（如「需灵根」「需扮演法消化魔药」「契约需灵兽认可」）。没有就省略。
5. ex 写题材特有字段：灵兽/宠物可写 属性/进化形态/习性/弱点；副本可写 类型/难度/人数/通关条件；血统强化可写 来源/副作用；规则可写 触发条件/违反后果；途径可写 对应序列/魔药主材。只写适用键，没有就省略。
6. rel 的 t 只能从词表选；to 优先引用输入里「本书已有词条」的名字；诡秘型书里同组相邻途径之间写 t=相邻可互换，note 写可换条件；宠物进化写 t=进化。
7. 输出必须是完整合法的 JSON（以 { 开头、以 } 结尾），词条数与顺序与输入一致；sh 字段保持输入里的书架不变（不要改书架），除非输入 sh 为空；cat 只写类别词，不要写括号说明。
8. 只保留力量体系相关的词条内容；如果输入里有明显不是体系设定的地点/人物/普通物品（商铺、丹药、杂物），总结里不要扩写它们。
""".trimIndent()
    }
}
